package com.music.streamx.desktop

import com.music.streamx.data.YtMusicRepository
import com.music.streamx.data.innertube.InnertubeParser
import com.music.streamx.data.innertube.StreamResolver
import com.music.streamx.data.listentogether.PartyPlayback
import com.music.streamx.data.lyrics.LyricLine
import com.music.streamx.data.lyrics.LyricsRepository
import com.music.streamx.data.lyrics.LyricsSource
import com.music.streamx.data.model.BrowseItem
import com.music.streamx.data.model.BrowseType
import com.music.streamx.data.model.HomeShelf
import com.music.streamx.data.model.SearchFilter
import com.music.streamx.data.model.SearchResult
import com.music.streamx.data.model.ShelfItem
import com.music.streamx.data.model.Song
import com.music.streamx.data.model.UiState
import com.music.streamx.data.model.durationMillis
import com.music.streamx.data.sources.SourceTrackKeys
import com.music.streamx.data.sources.TrackMatcher
import com.music.streamx.playback.PlaybackPosition
import com.music.streamx.ui.LyricsProviderState
import com.music.streamx.ui.player.RepeatModes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

data class DesktopDetail(
    val browseId: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val type: BrowseType,
    val state: UiState<List<Song>>,
)

/**
 * Coordinates feeds, playback, disk cache, lyrics, and Listen Together (Jam) sync on desktop.
 */
class DesktopController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val position = PlaybackPosition()
    val engine = FfmpegAudioEngine(
        position = position,
        onTrackEnded = { scope.launch { handleTrackEnded() } },
        onError = { msg -> postNotice(msg) },
    )

    val isPlaying: StateFlow<Boolean> = engine.isPlaying
    val isLoading: StateFlow<Boolean> = engine.isLoading
    val durationMs: StateFlow<Long> = engine.durationMs

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val _homeState = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    val homeState: StateFlow<UiState<List<HomeShelf>>> = _homeState.asStateFlow()

    private val _homeRefreshing = MutableStateFlow(false)
    val homeRefreshing: StateFlow<Boolean> = _homeRefreshing.asStateFlow()

    private val _streamxTracks = MutableStateFlow<UiState<List<Song>>>(UiState.Loading)
    val streamxTracks: StateFlow<UiState<List<Song>>> = _streamxTracks.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchFilter = MutableStateFlow(SearchFilter.ALL)
    val searchFilter: StateFlow<SearchFilter> = _searchFilter.asStateFlow()

    private val _searchResults = MutableStateFlow<UiState<List<SearchResult>>?>(null)
    val searchResults: StateFlow<UiState<List<SearchResult>>?> = _searchResults.asStateFlow()

    private val _searchSuggestions = MutableStateFlow<List<String>>(emptyList())
    val searchSuggestions: StateFlow<List<String>> = _searchSuggestions.asStateFlow()

    private val _streamxSearchResults = MutableStateFlow<UiState<List<Song>>?>(null)
    val streamxSearchResults: StateFlow<UiState<List<Song>>?> = _streamxSearchResults.asStateFlow()

    private val _detail = MutableStateFlow<DesktopDetail?>(null)
    val detail: StateFlow<DesktopDetail?> = _detail.asStateFlow()

    private val _queue = MutableStateFlow<List<Song>>(emptyList())
    val queue: StateFlow<List<Song>> = _queue.asStateFlow()

    private val _queueIndex = MutableStateFlow(-1)
    val queueIndex: StateFlow<Int> = _queueIndex.asStateFlow()

    private val _repeatMode = MutableStateFlow(RepeatModes.OFF)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    private val _shuffleEnabled = MutableStateFlow(false)
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled.asStateFlow()

    private val _autoplayEnabled = MutableStateFlow(true)
    val autoplayEnabled: StateFlow<Boolean> = _autoplayEnabled.asStateFlow()

    private val _lyrics = MutableStateFlow<List<LyricLine>?>(null)
    val lyrics: StateFlow<List<LyricLine>?> = _lyrics.asStateFlow()

    private val _lyricsSource = MutableStateFlow<LyricsSource?>(null)
    val lyricsSource: StateFlow<LyricsSource?> = _lyricsSource.asStateFlow()

    private val _lyricsUnavailable = MutableStateFlow(false)
    val lyricsUnavailable: StateFlow<Boolean> = _lyricsUnavailable.asStateFlow()

    private val _lyricsProviderStates = MutableStateFlow<Map<LyricsSource, LyricsProviderState>>(emptyMap())
    val lyricsProviderStates: StateFlow<Map<LyricsSource, LyricsProviderState>> = _lyricsProviderStates.asStateFlow()

    val currentSong: Song?
        get() = _queue.value.getOrNull(_queueIndex.value)

    private var playJob: Job? = null
    private var lyricsJob: Job? = null
    private var suggestJob: Job? = null
    private var searchJob: Job? = null
    private var detailJob: Job? = null
    private var startDelayJob: Job? = null
    private var noticeJob: Job? = null

    private var lastAppliedJamSeq = -1L
    private var lastAppliedJamQueueSeq = -1L
    private var reconcileQuietUntilMs = 0L
    private var driftStrikes = 0
    private var driftCooldownUntilMs = 0L
    private var lastJamCode: String? = null

    init {
        engine.setVolume(DesktopStore.volume.value)
        loadHome()
        loadStreamxLibrary()
        observeJam()
    }

    fun postNotice(message: String) {
        _notice.value = message
        noticeJob?.cancel()
        noticeJob = scope.launch {
            delay(4_000L)
            if (_notice.value == message) _notice.value = null
        }
    }

    fun clearNotice() {
        _notice.value = null
    }

    fun loadHome(refresh: Boolean = false) {
        scope.launch {
            if (refresh) _homeRefreshing.value = true else _homeState.value = UiState.Loading
            val ytResult = YtMusicRepository.home()
            val sxShelves = runCatching {
                StreamXServerClient.fetchHomeShelves(
                    DesktopStore.streamxServerUrl.value,
                    DesktopStore.streamxToken.value,
                )
            }.getOrDefault(emptyList())
            val ytShelves = ytResult.getOrNull()?.shelves.orEmpty()
            val combined = sxShelves + ytShelves
            _homeState.value = if (combined.isNotEmpty()) {
                UiState.Success(combined)
            } else {
                UiState.Error(ytResult.exceptionOrNull()?.message ?: "Could not load home feed")
            }
            _homeRefreshing.value = false
        }
    }

    fun loadStreamxLibrary() {
        scope.launch {
            _streamxTracks.value = UiState.Loading
            val result = runCatching {
                StreamXServerClient.fetchTracks(
                    DesktopStore.streamxServerUrl.value,
                    DesktopStore.streamxToken.value,
                    limit = 60,
                )
            }
            _streamxTracks.value = result.fold(
                onSuccess = { UiState.Success(it) },
                onFailure = { UiState.Error(it.message ?: "Failed to connect to StreamX server") },
            )
        }
    }

    fun onSearchQueryChange(newQuery: String) {
        _searchQuery.value = newQuery
        suggestJob?.cancel()
        if (newQuery.isBlank()) {
            _searchSuggestions.value = emptyList()
            _searchResults.value = null
            _streamxSearchResults.value = null
            return
        }
        suggestJob = scope.launch {
            delay(250L)
            YtMusicRepository.searchSuggestions(newQuery)
                .onSuccess { _searchSuggestions.value = it }
        }
    }

    fun onSearchFilterChange(filter: SearchFilter) {
        _searchFilter.value = filter
        if (_searchQuery.value.isNotBlank()) submitSearch()
    }

    fun submitSearch(queryOverride: String? = null) {
        val q = (queryOverride ?: _searchQuery.value).trim()
        if (queryOverride != null) _searchQuery.value = q
        if (q.isBlank()) return
        searchJob?.cancel()
        searchJob = scope.launch {
            _searchResults.value = UiState.Loading
            _streamxSearchResults.value = UiState.Loading
            val sxJob = launch {
                val res = runCatching {
                    StreamXServerClient.searchTracks(
                        DesktopStore.streamxServerUrl.value,
                        DesktopStore.streamxToken.value,
                        q,
                    )
                }
                _streamxSearchResults.value = res.fold(
                    onSuccess = { UiState.Success(it) },
                    onFailure = { UiState.Error(it.message ?: "StreamX search failed") },
                )
            }
            val ytRes = YtMusicRepository.searchPage(q, _searchFilter.value, anonymous = true)
            _searchResults.value = ytRes.fold(
                onSuccess = { UiState.Success(it.rows) },
                onFailure = { UiState.Error(it.message ?: "YouTube search failed") },
            )
            sxJob.join()
        }
    }

    fun openDetail(item: BrowseItem) {
        openDetail(item.browseId, item.title, item.subtitle, item.thumbnailUrl, item.type)
    }

    fun openDetail(
        browseId: String,
        title: String,
        subtitle: String,
        thumbnailUrl: String?,
        type: BrowseType = if (browseId.startsWith("UC")) BrowseType.ARTIST else BrowseType.ALBUM,
    ) {
        detailJob?.cancel()
        _detail.value = DesktopDetail(browseId, title, subtitle, thumbnailUrl, type, UiState.Loading)
        detailJob = scope.launch {
            val songsResult = if (browseId.startsWith("UC")) {
                YtMusicRepository.artistPage(browseId).map { it.songs }
            } else {
                YtMusicRepository.browseSongs(browseId).map { it.songs }
            }
            _detail.value = _detail.value?.copy(
                state = songsResult.fold(
                    onSuccess = { UiState.Success(it) },
                    onFailure = { UiState.Error(it.message ?: "Could not load tracks") },
                ),
            )
        }
    }

    fun closeDetail() {
        detailJob?.cancel()
        _detail.value = null
    }

    fun playFrom(songs: List<Song>, index: Int) {
        if (songs.isEmpty() || index !in songs.indices) return
        _queue.value = songs
        _queueIndex.value = index
        val song = songs[index]
        if (DesktopJam.state.value.inParty) {
            if (DesktopJam.state.value.controlsLocked) {
                postNotice("Only the Jam host can change tracks.")
                return
            }
            reconcileQuietUntilMs = System.currentTimeMillis() + 1_500L
            DesktopJam.setQueue(songs, index)
            DesktopJam.setTrack(song, 0L, isPlaying = true)
        }
        startSong(song, 0L, playWhenReady = true)
    }

    fun playNext(song: Song) {
        val current = _queue.value.toMutableList()
        val idx = _queueIndex.value
        if (current.isEmpty() || idx < 0) {
            playFrom(listOf(song), 0)
            return
        }
        val insertAt = (idx + 1).coerceAtMost(current.size)
        current.add(insertAt, song)
        _queue.value = current
        if (DesktopJam.state.value.inParty && !DesktopJam.state.value.controlsLocked) {
            reconcileQuietUntilMs = System.currentTimeMillis() + 1_500L
            DesktopJam.queueAdd(listOf(song), playNext = true)
        }
        postNotice("Playing next: ${song.title}")
    }

    fun addToQueue(song: Song) {
        val current = _queue.value.toMutableList()
        if (current.isEmpty() || _queueIndex.value < 0) {
            playFrom(listOf(song), 0)
            return
        }
        current.add(song)
        _queue.value = current
        if (DesktopJam.state.value.inParty && !DesktopJam.state.value.controlsLocked) {
            reconcileQuietUntilMs = System.currentTimeMillis() + 1_500L
            DesktopJam.queueAdd(listOf(song), playNext = false)
        }
        postNotice("Added to queue: ${song.title}")
    }

    fun togglePlayPause() {
        val song = currentSong ?: return
        val currentlyPlaying = engine.isPlaying.value
        if (DesktopJam.state.value.inParty) {
            if (DesktopJam.state.value.controlsLocked) {
                if (currentlyPlaying) engine.pause() else engine.play()
                return
            }
            val pos = engine.currentPositionMs()
            reconcileQuietUntilMs = System.currentTimeMillis() + 1_500L
            if (currentlyPlaying) {
                engine.pause()
                DesktopJam.pause(pos)
            } else {
                engine.play()
                DesktopJam.play(pos)
            }
            return
        }
        if (currentlyPlaying) {
            engine.pause()
        } else if (position.positionMs == 0L && engine.durationMs.value == 0L && !engine.isLoading.value) {
            startSong(song, 0L, playWhenReady = true)
        } else {
            engine.play()
        }
    }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        if (DesktopJam.state.value.inParty) {
            if (DesktopJam.state.value.controlsLocked) {
                postNotice("Only the Jam host can seek.")
                return
            }
            reconcileQuietUntilMs = System.currentTimeMillis() + 1_500L
            DesktopJam.seek(target)
        }
        engine.seek(target)
    }

    fun seekFraction(fraction: Float) {
        val dur = engine.durationMs.value.takeIf { it > 0L }
            ?: currentSong?.durationMillis()?.takeIf { it > 0L }
            ?: return
        val target = (fraction.coerceIn(0f, 1f) * dur).toLong()
            .coerceIn(0L, (dur - 500L).coerceAtLeast(0L))
        seekTo(target)
    }

    fun next() {
        val list = _queue.value
        if (list.isEmpty()) return
        if (DesktopJam.state.value.inParty) {
            if (DesktopJam.state.value.controlsLocked) {
                postNotice("Only the Jam host can skip tracks.")
                return
            }
            val nextIdx = nextIndex() ?: return
            reconcileQuietUntilMs = System.currentTimeMillis() + 1_500L
            DesktopJam.next()
            jumpTo(nextIdx, publishJam = false)
            return
        }
        val nextIdx = nextIndex()
        if (nextIdx != null) {
            jumpTo(nextIdx, publishJam = false)
        } else if (_autoplayEnabled.value) {
            loadRadioAndAdvance()
        }
    }

    fun previous() {
        if (engine.currentPositionMs() > 3_500L) {
            seekTo(0L)
            return
        }
        val idx = _queueIndex.value
        val prevIdx = when {
            idx > 0 -> idx - 1
            _repeatMode.value == RepeatModes.ALL && _queue.value.isNotEmpty() -> _queue.value.lastIndex
            else -> return
        }
        if (DesktopJam.state.value.inParty) {
            if (DesktopJam.state.value.controlsLocked) {
                postNotice("Only the Jam host can skip tracks.")
                return
            }
            reconcileQuietUntilMs = System.currentTimeMillis() + 1_500L
            DesktopJam.previous()
            jumpTo(prevIdx, publishJam = false)
            return
        }
        jumpTo(prevIdx, publishJam = false)
    }

    fun jumpTo(index: Int, publishJam: Boolean = true) {
        val list = _queue.value
        if (index !in list.indices) return
        _queueIndex.value = index
        val song = list[index]
        if (publishJam && DesktopJam.state.value.inParty) {
            if (DesktopJam.state.value.controlsLocked) {
                postNotice("Only the Jam host can change tracks.")
                return
            }
            reconcileQuietUntilMs = System.currentTimeMillis() + 1_500L
            DesktopJam.setTrack(song, 0L, isPlaying = true)
        }
        startSong(song, 0L, playWhenReady = true)
    }

    fun removeFromQueue(index: Int) {
        val list = _queue.value.toMutableList()
        if (index !in list.indices) return
        val removed = list.removeAt(index)
        var curIdx = _queueIndex.value
        if (index < curIdx) curIdx--
        else if (index == curIdx) curIdx = curIdx.coerceAtMost(list.lastIndex)
        _queue.value = list
        _queueIndex.value = curIdx
        if (DesktopJam.state.value.inParty && !DesktopJam.state.value.controlsLocked) {
            reconcileQuietUntilMs = System.currentTimeMillis() + 1_500L
            DesktopJam.queueRemove(removed.videoId)
        }
    }

    fun moveInQueue(fromIndex: Int, toIndex: Int) {
        val list = _queue.value.toMutableList()
        if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) return
        val moved = list.removeAt(fromIndex)
        list.add(toIndex, moved)
        var curIdx = _queueIndex.value
        curIdx = when {
            curIdx == fromIndex -> toIndex
            fromIndex < curIdx && toIndex >= curIdx -> curIdx - 1
            fromIndex > curIdx && toIndex <= curIdx -> curIdx + 1
            else -> curIdx
        }
        _queue.value = list
        _queueIndex.value = curIdx
        if (DesktopJam.state.value.inParty && !DesktopJam.state.value.controlsLocked) {
            reconcileQuietUntilMs = System.currentTimeMillis() + 1_500L
            DesktopJam.queueMove(fromIndex, toIndex, moved.videoId)
        }
    }

    fun clearQueue() {
        val current = currentSong
        if (current != null) {
            _queue.value = listOf(current)
            _queueIndex.value = 0
        } else {
            _queue.value = emptyList()
            _queueIndex.value = -1
        }
        if (DesktopJam.state.value.inParty && !DesktopJam.state.value.controlsLocked) {
            reconcileQuietUntilMs = System.currentTimeMillis() + 1_500L
            DesktopJam.queueClear()
        }
    }

    fun toggleShuffle() {
        val next = !_shuffleEnabled.value
        _shuffleEnabled.value = next
        if (next && _queue.value.size > 2) {
            val idx = _queueIndex.value
            val current = _queue.value.getOrNull(idx)
            val rest = _queue.value.filterIndexed { i, _ -> i != idx }.shuffled()
            if (current != null) {
                _queue.value = listOf(current) + rest
                _queueIndex.value = 0
                if (DesktopJam.state.value.inParty && !DesktopJam.state.value.controlsLocked) {
                    DesktopJam.setQueue(_queue.value, 0)
                }
            }
        }
    }

    fun cycleRepeat() {
        _repeatMode.value = when (_repeatMode.value) {
            RepeatModes.OFF -> RepeatModes.ALL
            RepeatModes.ALL -> RepeatModes.ONE
            else -> RepeatModes.OFF
        }
    }

    fun toggleAutoplay() {
        _autoplayEnabled.value = !_autoplayEnabled.value
    }

    private fun nextIndex(): Int? {
        val list = _queue.value
        val idx = _queueIndex.value
        if (list.isEmpty()) return null
        return when {
            idx + 1 in list.indices -> idx + 1
            _repeatMode.value == RepeatModes.ALL -> 0
            else -> null
        }
    }

    private suspend fun handleTrackEnded() {
        if (_repeatMode.value == RepeatModes.ONE) {
            currentSong?.let { startSong(it, 0L, playWhenReady = true) }
            return
        }
        if (DesktopJam.state.value.inParty) {
            val jam = DesktopJam.state.value
            if (!jam.controlsLocked && (jam.you?.isHost == true || jam.playback.updatedBy == jam.you?.memberId || !jam.hostOnlyControl)) {
                val nextIdx = nextIndex()
                if (nextIdx != null) {
                    DesktopJam.next()
                    jumpTo(nextIdx, publishJam = false)
                }
            }
            return
        }
        val nextIdx = nextIndex()
        if (nextIdx != null) {
            jumpTo(nextIdx, publishJam = false)
        } else if (_autoplayEnabled.value) {
            loadRadioAndAdvance()
        } else {
            engine.stop()
        }
    }

    private fun loadRadioAndAdvance() {
        val seed = currentSong ?: return
        val ytSeed = if (SourceTrackKeys.parse(seed.videoId) == null) seed.videoId else null
        if (ytSeed == null) return
        scope.launch {
            val radio = YtMusicRepository.radio(ytSeed).getOrNull().orEmpty()
                .filterNot { candidate -> _queue.value.any { it.videoId == candidate.videoId } }
            if (radio.isNotEmpty()) {
                val startAt = _queue.value.size
                _queue.value = _queue.value + radio.map { it.copy(queueTier = com.music.streamx.data.model.QueueTier.AUTOPLAY) }
                jumpTo(startAt, publishJam = DesktopJam.state.value.inParty)
            } else {
                engine.stop()
            }
        }
    }

    private fun startSong(song: Song, startMs: Long, playWhenReady: Boolean) {
        playJob?.cancel()
        startDelayJob?.cancel()
        fetchLyrics(song)
        prewarmUpcoming()

        playJob = scope.launch {
            try {
                val knownDuration = song.durationMillis()
                val cached = DesktopAudioCache.cachedFile(song.videoId)
                if (cached != null) {
                    engine.load(cached.absolutePath, emptyMap(), startMs, playWhenReady, knownDuration)
                    return@launch
                }

                val parsedSource = SourceTrackKeys.parse(song.videoId)
                if (parsedSource != null) {
                    val target = StreamXServerClient.streamTarget(
                        DesktopStore.streamxServerUrl.value,
                        DesktopStore.streamxToken.value,
                        parsedSource.second,
                    )
                    // Verify server accessibility quickly; if unavailable/different server, fall back to YouTube.
                    val fallbackYt = resolveWithServerOrFallback(song, target)
                    if (fallbackYt != null) {
                        val headers = StreamResolver.mediaHeadersFor(fallbackYt)
                        DesktopAudioCache.cacheInBackground(song.videoId, fallbackYt, headers)
                        engine.load(fallbackYt, headers, startMs, playWhenReady, knownDuration)
                    } else {
                        DesktopAudioCache.cacheInBackground(song.videoId, target.url, target.headers)
                        engine.load(target.url, target.headers, startMs, playWhenReady, knownDuration)
                    }
                    return@launch
                }

                val resolvedUrl = withContext(Dispatchers.IO) {
                    StreamResolver.resolve(song.videoId)
                }
                val headers = StreamResolver.mediaHeadersFor(resolvedUrl)
                DesktopAudioCache.cacheInBackground(song.videoId, resolvedUrl, headers)
                engine.load(resolvedUrl, headers, startMs, playWhenReady, knownDuration)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postNotice(e.message ?: "Failed to play ${song.title}")
            }
        }
    }

    private suspend fun resolveWithServerOrFallback(
        song: Song,
        target: StreamXServerClient.StreamTarget,
    ): String? {
        val reachable = runCatching {
            val req = okhttp3.Request.Builder()
                .url(target.url)
                .head()
                .apply { target.headers.forEach { (k, v) -> header(k, v) } }
                .build()
            com.music.streamx.data.Http.client.newCall(req).execute().use { it.isSuccessful || it.code == 206 }
        }.getOrDefault(false)
        if (reachable) return null
        if (song.title.isBlank()) return null

        val matchTarget = TrackMatcher.targetOf(song)
        for (q in TrackMatcher.queries(matchTarget)) {
            val candidates = YtMusicRepository.search(q, SearchFilter.SONGS)
                .getOrNull()
                ?.filterIsInstance<SearchResult.Track>()
                ?.map { it.song }
                .orEmpty()
            val best = TrackMatcher.best(candidates, matchTarget) ?: continue
            return runCatching { StreamResolver.resolve(best.videoId) }.getOrNull()
        }
        return null
    }

    private fun prewarmUpcoming() {
        val nextSong = _queue.value.getOrNull(_queueIndex.value + 1) ?: return
        scope.launch {
            delay(4_000L)
            if (DesktopAudioCache.isCached(nextSong.videoId)) return@launch
            val parsed = SourceTrackKeys.parse(nextSong.videoId)
            if (parsed != null) {
                StreamXServerClient.warmTrack(
                    DesktopStore.streamxServerUrl.value,
                    DesktopStore.streamxToken.value,
                    parsed.second,
                )
            } else {
                runCatching { StreamResolver.resolve(nextSong.videoId) }
            }
        }
    }

    private fun fetchLyrics(song: Song) {
        lyricsJob?.cancel()
        _lyrics.value = null
        _lyricsSource.value = null
        _lyricsUnavailable.value = false
        _lyricsProviderStates.value = emptyMap()
        lyricsJob = scope.launch {
            val result = LyricsRepository.lyrics(
                videoId = SourceTrackKeys.parse(song.videoId)?.second ?: song.videoId,
                title = song.title,
                artist = song.artist,
                durationMs = song.durationMillis(),
                album = song.albumName,
                onSourceStarted = { src ->
                    _lyricsProviderStates.value = _lyricsProviderStates.value + (src to LyricsProviderState.FETCHING)
                },
                onSourceResult = { src, res ->
                    val next = if (res != null) LyricsProviderState.FOUND else LyricsProviderState.NOT_FOUND
                    _lyricsProviderStates.value = _lyricsProviderStates.value + (src to next)
                },
            )
            if (result != null) {
                _lyrics.value = result.lines
                _lyricsSource.value = result.source
            } else {
                _lyricsUnavailable.value = true
            }
        }
    }

    private fun observeJam() {
        scope.launch {
            DesktopJam.state.collectLatest { jam ->
                if (!jam.inParty) {
                    lastJamCode = null
                    lastAppliedJamSeq = -1L
                    lastAppliedJamQueueSeq = -1L
                    return@collectLatest
                }
                if (lastJamCode != jam.code) {
                    lastJamCode = jam.code
                    lastAppliedJamSeq = -1L
                    lastAppliedJamQueueSeq = -1L
                }
                reconcileJam(jam)
            }
        }
        scope.launch {
            while (isActive) {
                delay(1_000L)
                val jam = DesktopJam.state.value
                if (jam.inParty && jam.playback.isPlaying && jam.clockSynced) {
                    checkJamDrift(jam)
                }
            }
        }
    }

    private fun reconcileJam(jam: DesktopJam.State) {
        if (System.currentTimeMillis() < reconcileQuietUntilMs) return

        if (jam.queue.seq > lastAppliedJamQueueSeq && jam.queue.items.isNotEmpty()) {
            lastAppliedJamQueueSeq = jam.queue.seq
            _queue.value = jam.queue.items.map { it.toSong() }
            _queueIndex.value = jam.queue.index.coerceIn(-1, _queue.value.lastIndex)
        }

        val pb: PartyPlayback = jam.playback
        val track = pb.track ?: return
        val newSeq = pb.seq > lastAppliedJamSeq
        if (newSeq) lastAppliedJamSeq = pb.seq

        val cur = currentSong
        if (cur?.videoId != track.videoId) {
            val idxInQueue = _queue.value.indexOfFirst { it.videoId == track.videoId }
            if (idxInQueue >= 0) {
                _queueIndex.value = idxInQueue
            } else {
                val song = track.toSong()
                _queue.value = listOf(song)
                _queueIndex.value = 0
            }
            val targetPos = DesktopJam.partyPositionMs() ?: pb.positionMs
            val waitMs = DesktopJam.msUntilStart()
            if (pb.isPlaying && waitMs > 50L) {
                startSong(currentSong ?: track.toSong(), targetPos, playWhenReady = false)
                startDelayJob?.cancel()
                startDelayJob = scope.launch {
                    delay(waitMs)
                    engine.play()
                }
            } else {
                startSong(currentSong ?: track.toSong(), targetPos, playWhenReady = pb.isPlaying)
            }
            return
        }

        if (newSeq) {
            if (pb.isPlaying && !engine.isPlaying.value) {
                val waitMs = DesktopJam.msUntilStart()
                val targetPos = DesktopJam.partyPositionMs() ?: pb.positionMs
                if (abs(engine.currentPositionMs() - targetPos) > 800L) engine.seek(targetPos)
                if (waitMs > 50L) {
                    startDelayJob?.cancel()
                    startDelayJob = scope.launch {
                        delay(waitMs)
                        engine.play()
                    }
                } else {
                    engine.play()
                }
            } else if (!pb.isPlaying && engine.isPlaying.value) {
                startDelayJob?.cancel()
                engine.pause()
                if (abs(engine.currentPositionMs() - pb.positionMs) > 800L) {
                    engine.seek(pb.positionMs)
                }
            }
        }
    }

    private fun checkJamDrift(jam: DesktopJam.State) {
        if (System.currentTimeMillis() < reconcileQuietUntilMs) return
        if (System.currentTimeMillis() < driftCooldownUntilMs) return
        if (!engine.isPlaying.value || engine.isLoading.value) return
        val expected = DesktopJam.partyPositionMs() ?: return
        val actual = engine.currentPositionMs()
        if (abs(actual - expected) > 1_500L) {
            driftStrikes++
            if (driftStrikes >= 2) {
                driftStrikes = 0
                driftCooldownUntilMs = System.currentTimeMillis() + 3_000L
                engine.seek(expected)
            }
        } else {
            driftStrikes = 0
        }
    }
}
