package com.music.streamx.desktop

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.music.streamx.data.lyrics.LyricLine
import com.music.streamx.data.lyrics.LyricsSource
import com.music.streamx.data.lyrics.LyricsTranslation
import com.music.streamx.data.model.Song
import com.music.streamx.data.settings.AudioQuality
import com.music.streamx.data.settings.LastPlayerScreen
import com.music.streamx.data.settings.LibrarySort
import com.music.streamx.data.settings.LibraryViewType
import com.music.streamx.data.settings.MixBlend
import com.music.streamx.data.settings.SmartAnalysis
import com.music.streamx.data.settings.TransitionWindow
import com.music.streamx.ui.AppUiHost
import com.music.streamx.ui.player.AudioOutputDevice
import com.music.streamx.ui.player.AudioOutputKind
import com.music.streamx.ui.player.CanvasVideoSpec
import com.music.streamx.ui.player.LyricsRomanizationResult
import com.music.streamx.ui.player.LyricsTranslationResult
import com.music.streamx.ui.player.OutputFormatUi
import com.music.streamx.ui.player.PartyUi
import com.music.streamx.ui.player.PlayerHost
import com.music.streamx.ui.player.PlayerSettingsSource
import com.music.streamx.ui.player.SystemVolume
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class DesktopAppUiHost : AppUiHost {
    override val swipeToPlayNext = MutableStateFlow(false)
    private val _homeRecentsViewType = MutableStateFlow(LibraryViewType.GRID)
    override val homeRecentsViewType: StateFlow<LibraryViewType> = _homeRecentsViewType.asStateFlow()
    override val pinnedPlaylists = MutableStateFlow<List<String>>(emptyList())
    override val librarySort = MutableStateFlow(LibrarySort.DEFAULT)

    override fun setHomeRecentsViewType(value: LibraryViewType) {
        _homeRecentsViewType.value = value
    }

    @Composable
    override fun downloadedIds(): Set<String> = emptySet()
}

class DesktopPlayerSettings : PlayerSettingsSource {
    override val animatedCanvas = MutableStateFlow(false)
    override val audioQualityCellular = MutableStateFlow(AudioQuality.HIGH)
    override val audioQualityWifi = MutableStateFlow(AudioQuality.LOSSLESS)
    override val canvasOverCellular = MutableStateFlow(false)
    override val fullBleedArtwork = MutableStateFlow(false)
    override val hideSongStatus = MutableStateFlow(false)
    override val showQueueHistory = MutableStateFlow(false)
    override val hideVolumeBar = MutableStateFlow(false)
    override val hideStatusBar = MutableStateFlow(false)

    private val _lastPlayerScreen = MutableStateFlow(LastPlayerScreen.MAIN)
    override val lastPlayerScreen: StateFlow<LastPlayerScreen> = _lastPlayerScreen.asStateFlow()

    override val legacyMeshGradient = MutableStateFlow(false)
    override val lyricsBlur = MutableStateFlow(false)

    private val _lyricsOffsetMs = MutableStateFlow(0)
    override val lyricsOffsetMs: StateFlow<Int> = _lyricsOffsetMs.asStateFlow()

    override val lyricsSourceOrder = MutableStateFlow(LyricsSource.entries)
    override val meteredConnection = MutableStateFlow<Boolean?>(false)
    override val preferUsbDac = MutableStateFlow(false)
    override val prioritizeSpotifyCanvas = MutableStateFlow(false)
    override val reduceAnimation = MutableStateFlow(true)
    override val reduceDynamicBlur = MutableStateFlow(true)
    override val showNerdStats = MutableStateFlow(false)
    override val smartAnalysis = MutableStateFlow(SmartAnalysis())
    override val smartFadeEnabled = MutableStateFlow(false)
    override val smartMixInProgress = MutableStateFlow(false)
    override val smartMixBlend = MutableStateFlow<MixBlend?>(null)
    override val smartTransitionWindow = MutableStateFlow<TransitionWindow?>(null)
    override val spotifyCanvasAutoHide = MutableStateFlow(true)
    override val syncedLyrics = MutableStateFlow(true)
    override val translationLanguage = MutableStateFlow("")
    override val versionAlignmentInProgress = MutableStateFlow(false)

    override fun setLastPlayerScreen(value: LastPlayerScreen) {
        _lastPlayerScreen.value = value
    }

    override fun setLyricsOffsetMs(value: Int) {
        _lyricsOffsetMs.value = value.coerceIn(-5_000, 5_000)
    }
}

class DesktopPlayerHost(
    private val engine: FfmpegAudioEngine,
    private val onToast: (String) -> Unit,
) : PlayerHost {
    override val settings: PlayerSettingsSource = DesktopPlayerSettings()

    override fun cachedCanvas(song: Song) = null

    override suspend fun canvasFor(song: Song) = null

    @Composable
    override fun CanvasVideo(spec: CanvasVideoSpec, modifier: Modifier) = Unit

    @Composable
    override fun rememberRemoteArtworkUrl(song: Song?): String? = song?.thumbnailUrl

    override val volume: SystemVolume = object : SystemVolume {
        override val level: StateFlow<Float> = DesktopStore.volume

        override fun set(level: Float) {
            DesktopStore.setVolume(level)
            engine.setVolume(level)
        }

        override fun refresh() = Unit
    }

    @Composable
    override fun rememberAudioOutputs(): List<AudioOutputDevice> = listOf(
        AudioOutputDevice(0, "System Audio (JavaSound)", AudioOutputKind.OTHER, isActive = true),
    )

    @Composable
    override fun rememberOutputPicker(onOpen: () -> Unit): () -> Unit = onOpen

    override fun selectAudioOutput(id: Int?) = Unit

    override val outputFormat = MutableStateFlow(OutputFormatUi("48 kHz · 16-bit PCM", carriesHiRes = false))

    override val party: StateFlow<PartyUi> = DesktopJam.partyUi

    override suspend fun translateLyrics(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
    ): LyricsTranslationResult = when (val res = LyricsTranslation.translate(trackId, lines, targetLanguageTag)) {
        is LyricsTranslation.Result.Translated -> LyricsTranslationResult.Translated(res.lines)
        is LyricsTranslation.Result.SameLanguage -> LyricsTranslationResult.SameLanguage(res.language)
        LyricsTranslation.Result.Unavailable -> LyricsTranslationResult.Unavailable
    }

    override suspend fun romanizeLyrics(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
    ): LyricsRomanizationResult = when (val res = LyricsTranslation.romanize(trackId, lines, targetLanguageTag)) {
        is LyricsTranslation.RomanizationResult.Romanized -> LyricsRomanizationResult.Romanized(res.lines)
        LyricsTranslation.RomanizationResult.AlreadyRomanized -> LyricsRomanizationResult.AlreadyRomanized
        LyricsTranslation.RomanizationResult.Unavailable -> LyricsRomanizationResult.Unavailable
    }

    override fun showMessage(message: String) = onToast(message)

    @Composable
    override fun AudioPipelineDialog(hazeState: HazeState, isPlaying: Boolean, onDismiss: () -> Unit) {
        val vol by DesktopStore.volume.collectAsState()
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Audio Output") },
            text = {
                Text(
                    "Decoder: Bundled/System FFmpeg\n" +
                        "Output: JavaSound 48 kHz · 16-bit Stereo PCM\n" +
                        "Volume: ${(vol * 100).toInt()}%",
                )
            },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text("Close") }
            },
        )
    }
}
