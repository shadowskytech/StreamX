package com.music.streamx.desktop

import com.music.streamx.playback.PlaybackPosition
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.concurrent.thread

/**
 * Self-contained desktop audio player backed by a bundled (or PATH) `ffmpeg`
 * binary decoding to 48 kHz 16-bit stereo PCM into JavaSound [SourceDataLine].
 */
class FfmpegAudioEngine(
    val position: PlaybackPosition,
    private val onTrackEnded: () -> Unit,
    private val onError: (String) -> Unit,
) {
    private val isWindows = System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)
    private val pcmFormat = AudioFormat(48_000f, 16, 2, true, false)

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val generation = AtomicLong(0L)
    private val paused = AtomicBoolean(false)

    @Volatile
    private var volume: Float = 1f

    @Volatile
    private var currentSource: String? = null

    @Volatile
    private var currentHeaders: Map<String, String> = emptyMap()

    @Volatile
    private var currentBaseMs: Long = 0L

    @Volatile
    private var activeProcess: Process? = null

    @Volatile
    private var activeLine: SourceDataLine? = null

    private var workerThread: Thread? = null

    fun setVolume(value: Float) {
        volume = value.coerceIn(0f, 1f)
    }

    fun load(
        source: String,
        headers: Map<String, String> = emptyMap(),
        startPositionMs: Long = 0L,
        playWhenReady: Boolean = true,
        knownDurationMs: Long = 0L,
    ) {
        val gen = generation.incrementAndGet()
        teardownCurrent()

        currentSource = source
        currentHeaders = headers
        currentBaseMs = startPositionMs.coerceAtLeast(0L)
        _durationMs.value = knownDurationMs.coerceAtLeast(0L)
        paused.set(!playWhenReady)
        _isPlaying.value = playWhenReady
        _isLoading.value = true
        position.seeks++
        position.advancing = false
        position.report(currentBaseMs, System.nanoTime())

        startStreamThread(gen, source, headers, currentBaseMs)
    }

    fun play() {
        if (currentSource == null) return
        paused.set(false)
        _isPlaying.value = true
        activeLine?.let { line ->
            runCatching { line.start() }
        }
        position.advancing = !_isLoading.value
    }

    fun pause() {
        paused.set(true)
        _isPlaying.value = false
        position.advancing = false
        activeLine?.let { line ->
            runCatching { line.stop() }
        }
        position.report(currentPositionMs(), System.nanoTime())
    }

    fun seek(positionMs: Long) {
        val source = currentSource ?: return
        val clamped = positionMs.coerceAtLeast(0L).let { pos ->
            val dur = _durationMs.value
            if (dur > 0L) pos.coerceAtMost(dur) else pos
        }
        val gen = generation.incrementAndGet()
        teardownCurrent()

        currentBaseMs = clamped
        _isLoading.value = true
        position.seeks++
        position.advancing = false
        position.report(clamped, System.nanoTime())
        startStreamThread(gen, source, currentHeaders, clamped)
    }

    fun currentPositionMs(): Long {
        val line = activeLine
        return if (line != null && line.isOpen) {
            currentBaseMs + (line.microsecondPosition / 1000L)
        } else {
            position.positionMs
        }
    }

    fun stop() {
        generation.incrementAndGet()
        teardownCurrent()
        currentSource = null
        currentHeaders = emptyMap()
        currentBaseMs = 0L
        paused.set(false)
        _isPlaying.value = false
        _isLoading.value = false
        _durationMs.value = 0L
        position.advancing = false
        position.report(0L, System.nanoTime())
    }

    private fun teardownCurrent() {
        runCatching { activeProcess?.destroyForcibly() }
        activeProcess = null
        runCatching {
            activeLine?.apply {
                stop()
                flush()
                close()
            }
        }
        activeLine = null
    }

    private fun startStreamThread(
        gen: Long,
        source: String,
        headers: Map<String, String>,
        startMs: Long,
    ) {
        val ffmpeg = findFfmpegBinary()
        if (ffmpeg == null) {
            _isLoading.value = false
            _isPlaying.value = false
            onError("FFmpeg binary not found. Bundle ffmpeg or install it in PATH.")
            return
        }

        workerThread = thread(isDaemon = true, name = "StreamX-Audio-$gen") {
            var process: Process? = null
            var line: SourceDataLine? = null
            try {
                val cmd = buildFfmpegCommand(ffmpeg, source, headers, startMs)
                process = ProcessBuilder(cmd).start()
                if (generation.get() != gen) {
                    process.destroyForcibly()
                    return@thread
                }
                activeProcess = process

                val stderrLines = mutableListOf<String>()
                val stderrThread = thread(isDaemon = true, name = "StreamX-FFmpegErr-$gen") {
                    BufferedReader(InputStreamReader(process.errorStream)).use { reader ->
                        while (true) {
                            val text = reader.readLine() ?: break
                            synchronized(stderrLines) {
                                if (stderrLines.size < 32) stderrLines.add(text)
                            }
                            parseDurationMs(text)?.let { parsedDur ->
                                if (_durationMs.value <= 0L && generation.get() == gen) {
                                    _durationMs.value = parsedDur
                                }
                            }
                        }
                    }
                }

                val info = DataLine.Info(SourceDataLine::class.java, pcmFormat)
                val openedLine = (AudioSystem.getLine(info) as SourceDataLine).apply {
                    open(pcmFormat, 32_768)
                    if (!paused.get()) start()
                }
                if (generation.get() != gen) {
                    runCatching { openedLine.close() }
                    process.destroyForcibly()
                    return@thread
                }
                line = openedLine
                activeLine = openedLine

                val buf = ByteArray(16_384)
                var lastReportMs = 0L
                var deliveredAny = false
                process.inputStream.use { input ->
                    while (generation.get() == gen) {
                        while (paused.get() && generation.get() == gen) {
                            Thread.sleep(20L)
                        }
                        if (generation.get() != gen) break
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue

                        if (!deliveredAny) {
                            deliveredAny = true
                            _isLoading.value = false
                            position.advancing = !paused.get()
                        }
                        val validBytes = read - (read % 4)
                        if (validBytes > 0) {
                            applyGainInPlace(buf, validBytes, volume)
                            openedLine.write(buf, 0, validBytes)
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastReportMs >= 200L) {
                            lastReportMs = now
                            position.report(
                                currentBaseMs + (openedLine.microsecondPosition / 1000L),
                                System.nanoTime(),
                            )
                            position.advancing = !paused.get()
                        }
                    }
                }

                if (generation.get() == gen) {
                    if (!paused.get()) openedLine.drain()
                    val exitCode = process.waitFor()
                    stderrThread.join(500L)
                    if (generation.get() == gen) {
                        _isLoading.value = false
                        position.advancing = false
                        if (!deliveredAny && exitCode != 0) {
                            val detail = synchronized(stderrLines) { stderrLines.lastOrNull() }
                            _isPlaying.value = false
                            onError(detail ?: "Playback failed (ffmpeg exited $exitCode)")
                        } else if (deliveredAny) {
                            onTrackEnded()
                        }
                    }
                }
            } catch (t: Throwable) {
                if (generation.get() == gen) {
                    _isLoading.value = false
                    _isPlaying.value = false
                    position.advancing = false
                    onError(t.message ?: "Audio playback error")
                }
            } finally {
                runCatching { process?.destroyForcibly() }
                runCatching {
                    line?.apply {
                        stop()
                        close()
                    }
                }
                if (generation.get() == gen) {
                    activeProcess = null
                    activeLine = null
                }
            }
        }
    }

    private fun buildFfmpegCommand(
        ffmpeg: String,
        source: String,
        headers: Map<String, String>,
        startMs: Long,
    ): List<String> = buildList {
        add(ffmpeg)
        add("-hide_banner")
        add("-loglevel")
        add("info")
        add("-nostdin")
        val isHttp = source.startsWith("http://") || source.startsWith("https://")
        if (isHttp) {
            if (headers.isNotEmpty()) {
                val rawHeaders = headers.entries.joinToString("") { (k, v) -> "$k: $v\r\n" }
                add("-headers")
                add(rawHeaders)
            }
            add("-reconnect")
            add("1")
            add("-reconnect_streamed")
            add("1")
            add("-reconnect_delay_max")
            add("2")
        }
        if (startMs > 0L) {
            add("-ss")
            add(String.format(Locale.ROOT, "%.3f", startMs / 1000.0))
        }
        add("-i")
        add(source)
        add("-vn")
        add("-sn")
        add("-dn")
        add("-f")
        add("s16le")
        add("-ac")
        add("2")
        add("-ar")
        add("48000")
        add("pipe:1")
    }

    private fun applyGainInPlace(buf: ByteArray, length: Int, gain: Float) {
        if (gain >= 0.999f) return
        if (gain <= 0.001f) {
            buf.fill(0, 0, length)
            return
        }
        var i = 0
        while (i + 1 < length) {
            val lo = buf[i].toInt() and 0xFF
            val hi = buf[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buf[i] = (scaled and 0xFF).toByte()
            buf[i + 1] = ((scaled ushr 8) and 0xFF).toByte()
            i += 2
        }
    }

    private fun parseDurationMs(line: String): Long? {
        val match = DURATION_REGEX.find(line) ?: return null
        val hours = match.groupValues[1].toLongOrNull() ?: return null
        val mins = match.groupValues[2].toLongOrNull() ?: return null
        val secs = match.groupValues[3].toLongOrNull() ?: return null
        val centis = match.groupValues[4].padEnd(2, '0').take(2).toLongOrNull() ?: 0L
        return ((hours * 3600L + mins * 60L + secs) * 1000L) + centis * 10L
    }

    private fun findFfmpegBinary(): String? {
        val binName = if (isWindows) "ffmpeg.exe" else "ffmpeg"
        System.getenv("STREAMX_FFMPEG")?.takeIf { it.isNotBlank() }?.let { envPath ->
            val file = File(envPath)
            if (file.isFile) return file.absolutePath
        }
        System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let { resDir ->
            val bundled = File(resDir, binName)
            if (bundled.isFile) {
                if (!isWindows && !bundled.canExecute()) bundled.setExecutable(true)
                if (isWindows || bundled.canExecute()) return bundled.absolutePath
                // Read-only AppImage mounts cannot chmod; stage once into writable user cache.
                val cachedBin = File(DesktopStore.cacheDir, "bin/$binName")
                if (!cachedBin.isFile || cachedBin.length() != bundled.length()) {
                    cachedBin.parentFile?.mkdirs()
                    bundled.copyTo(cachedBin, overwrite = true)
                }
                cachedBin.setExecutable(true)
                if (cachedBin.canExecute()) return cachedBin.absolutePath
            }
        }
        val pathEntries = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
        for (dir in pathEntries) {
            if (dir.isBlank()) continue
            val candidate = File(dir, binName)
            if (candidate.isFile && candidate.canExecute()) return candidate.absolutePath
        }
        return null
    }

    companion object {
        private val DURATION_REGEX = Regex("""Duration:\s*(\d+):(\d{2}):(\d{2})\.(\d+)""")
    }
}
