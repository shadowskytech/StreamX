package com.music.streamx.desktop

import com.music.streamx.data.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Disk LRU audio cache using bounded 2 MB HTTP range requests to avoid
 * googlevideo continuous-stream pacing and make frequent songs instant offline hits.
 */
object DesktopAudioCache {
    private const val CHUNK_BYTES = 2L * 1024 * 1024
    private val dir = File(DesktopStore.cacheDir, "audio").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inflight = ConcurrentHashMap<String, Job>()

    init {
        dir.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    fun cachedFile(trackKey: String): File? {
        val file = entryFile(trackKey)
        if (!file.isFile || file.length() <= 0L) return null
        file.setLastModified(System.currentTimeMillis())
        return file
    }

    fun isCached(trackKey: String): Boolean = entryFile(trackKey).let { it.isFile && it.length() > 0L }

    fun cacheInBackground(trackKey: String, url: String, headers: Map<String, String>) {
        if (isCached(trackKey)) return
        if (inflight[trackKey]?.isActive == true) return
        var self: Job? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                downloadChunked(trackKey, url, headers)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep playback resilient; caching is best-effort.
            } finally {
                self?.let { inflight.remove(trackKey, it) }
            }
        }
        self = job
        inflight[trackKey] = job
        job.start()
    }

    private fun downloadChunked(trackKey: String, url: String, headers: Map<String, String>) {
        val target = entryFile(trackKey)
        if (target.isFile && target.length() > 0L) return
        val tmp = File(dir, "${keyHash(trackKey)}.tmp")
        tmp.delete()

        var offset = 0L
        var totalSize = -1L
        tmp.outputStream().use { out ->
            loop@ while (true) {
                val end = if (totalSize > 0) minOf(offset + CHUNK_BYTES - 1, totalSize - 1) else offset + CHUNK_BYTES - 1
                val req = Request.Builder()
                    .url(url)
                    .apply { headers.forEach { (k, v) -> header(k, v) } }
                    .header("Range", "bytes=$offset-$end")
                    .build()
                Http.client.newCall(req).execute().use { res ->
                    if (res.code == 416) {
                        if (offset > 0L) {
                            totalSize = offset
                            break@loop
                        }
                        tmp.delete()
                        return
                    }
                    if (!res.isSuccessful) {
                        tmp.delete()
                        return
                    }
                    val contentRange = res.header("Content-Range")
                    if (contentRange != null) {
                        val slash = contentRange.substringAfter('/', "").trim().toLongOrNull()
                        if (slash != null && slash > 0) totalSize = slash
                    } else if (res.code == 200) {
                        totalSize = res.body?.contentLength()?.takeIf { it > 0 } ?: -1L
                    }
                    val body = res.body ?: run {
                        tmp.delete()
                        return
                    }
                    val written = body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        var count = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            count += n
                        }
                        count
                    }
                    offset += written
                    if (res.code == 200 || written == 0L || written < CHUNK_BYTES || (totalSize > 0 && offset >= totalSize)) {
                        totalSize = offset
                    }
                }
                if (totalSize > 0 && offset >= totalSize) break
            }
        }
        if (tmp.length() > 0L) {
            tmp.renameTo(target)
            pruneIfNeeded()
        } else {
            tmp.delete()
        }
    }

    @Synchronized
    private fun pruneIfNeeded() {
        val maxBytes = DesktopStore.cacheLimitBytes.value
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".bin") }?.toMutableList() ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        files.sortBy { it.lastModified() }
        for (file in files) {
            if (total <= maxBytes) break
            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    private fun entryFile(trackKey: String): File = File(dir, "${keyHash(trackKey)}.bin")

    private fun keyHash(trackKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(trackKey.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }
}
