package com.music.streamx.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.music.streamx.data.Http
import com.music.streamx.data.MonotonicClock
import com.music.streamx.data.TrackLog
import com.music.streamx.data.innertube.InnerTubeXResolver
import com.music.streamx.data.innertube.InnertubeParser
import com.music.streamx.data.innertube.StreamResolver
import com.music.streamx.data.lyrics.LyricsTranslation
import com.music.streamx.data.model.LikeStatus
import com.music.streamx.data.model.ROW_ART_PX
import com.music.streamx.data.model.Song
import com.music.streamx.data.model.UiState
import com.music.streamx.data.model.artworkAt
import com.music.streamx.data.model.durationMillis
import com.music.streamx.ui.AppUi
import com.music.streamx.ui.LocalPullToRefreshEnabled
import com.music.streamx.ui.components.MessageState
import com.music.streamx.ui.components.SongRow
import com.music.streamx.ui.player.NowPlayingScreen
import com.music.streamx.ui.player.PlayerBack
import com.music.streamx.ui.player.PlayerPlatform
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath
import java.io.File

private enum class DesktopTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    SEARCH("Search", Icons.Rounded.Search),
    STREAMX("StreamX", Icons.Rounded.LibraryMusic),
    JAM("Jam", Icons.Rounded.Groups),
    SETTINGS("Settings", Icons.Rounded.Settings),
}

private val DarkDesktopColors = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    background = Color.Black,
    onBackground = Color.White,
    surface = Color(0xFF0D0D0F),
    onSurface = Color.White,
    surfaceVariant = Color(0xFF1C1C1E),
    onSurfaceVariant = Color(0xFF8E8E93),
    outline = Color(0xFF2C2C2E),
)

private val LightDesktopColors = lightColorScheme(
    primary = Color.Black,
    onPrimary = Color.White,
    background = Color.White,
    onBackground = Color.Black,
    surface = Color(0xFFF7F7F9),
    onSurface = Color.Black,
    surfaceVariant = Color(0xFFF2F2F7),
    onSurfaceVariant = Color(0xFF6E6E73),
    outline = Color(0xFFE5E5EA),
)

fun main() {
    val startNanos = System.nanoTime()
    MonotonicClock.nowMs = { (System.nanoTime() - startNanos) / 1_000_000L }
    TrackLog.echo = { level, tag, message, error ->
        if (level == 'E' || level == 'W') {
            System.err.println("[$level/$tag] $message${error?.let { ": ${it.message}" }.orEmpty()}")
        }
    }
    LyricsTranslation.cacheDir = File(DesktopStore.cacheDir, "lyrics_translation").apply { mkdirs() }
    StreamResolver.maxKbps = { Int.MAX_VALUE }
    StreamResolver.sourceEnabled = { true }
    StreamResolver.playbackEnabled = { true }
    InnerTubeXResolver.init(
        filesDir = DesktopStore.cacheDir,
        store = DesktopStore.innerTubeXConfigStore(),
        poTokenProvider = null,
    )

    val controller = DesktopController()
    AppUi.install(DesktopAppUiHost())
    PlayerPlatform.install(DesktopPlayerHost(controller.engine, controller::postNotice))

    SingletonImageLoader.setSafe { context: PlatformContext ->
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { Http.client }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(DesktopStore.cacheDir, "images").toOkioPath())
                    .maxSizeBytes(120L * 1024 * 1024)
                    .build()
            }
            .build()
    }

    application {
        val darkTheme by DesktopStore.darkTheme.collectAsState()
        var showNowPlaying by remember { mutableStateOf(false) }

        Window(
            onCloseRequest = {
                controller.engine.stop()
                exitApplication()
            },
            title = "StreamX",
            state = rememberWindowState(width = 1160.dp, height = 760.dp),
            onPreviewKeyEvent = { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                    if (PlayerBack.dispatch()) true
                    else if (showNowPlaying) {
                        showNowPlaying = false
                        true
                    } else if (controller.detail.value != null) {
                        controller.closeDetail()
                        true
                    } else false
                } else false
            },
        ) {
            MaterialTheme(colorScheme = if (darkTheme) DarkDesktopColors else LightDesktopColors) {
                CompositionLocalProvider(LocalPullToRefreshEnabled provides false) {
                    DesktopShell(
                        controller = controller,
                        showNowPlaying = showNowPlaying,
                        onShowNowPlaying = { showNowPlaying = it },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DesktopShell(
    controller: DesktopController,
    showNowPlaying: Boolean,
    onShowNowPlaying: (Boolean) -> Unit,
) {
    var selectedTab by remember { mutableStateOf(DesktopTab.HOME) }
    val detail by controller.detail.collectAsState()
    val queue by controller.queue.collectAsState()
    val queueIndex by controller.queueIndex.collectAsState()
    val isPlaying by controller.isPlaying.collectAsState()
    val isLoading by controller.isLoading.collectAsState()
    val durationMs by controller.durationMs.collectAsState()
    val repeatMode by controller.repeatMode.collectAsState()
    val shuffleEnabled by controller.shuffleEnabled.collectAsState()
    val autoplayEnabled by controller.autoplayEnabled.collectAsState()
    val lyrics by controller.lyrics.collectAsState()
    val lyricsSource by controller.lyricsSource.collectAsState()
    val lyricsUnavailable by controller.lyricsUnavailable.collectAsState()
    val lyricsProviderStates by controller.lyricsProviderStates.collectAsState()
    val notice by controller.notice.collectAsState()
    val jamState by DesktopJam.state.collectAsState()
    val currentSong = queue.getOrNull(queueIndex)

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    DesktopSidebar(
                        selectedTab = selectedTab,
                        jamCode = jamState.code,
                        onSelectTab = {
                            controller.closeDetail()
                            selectedTab = it
                        },
                    )
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        val activeDetail = detail
                        if (activeDetail != null) {
                            DesktopDetailView(
                                detail = activeDetail,
                                currentSong = currentSong,
                                isPlaying = isPlaying,
                                onBack = controller::closeDetail,
                                onPlay = { songs, idx -> controller.playFrom(songs, idx) },
                            )
                        } else when (selectedTab) {
                            DesktopTab.HOME -> {
                                val homeState by controller.homeState.collectAsState()
                                val homeRefreshing by controller.homeRefreshing.collectAsState()
                                val homeListState = rememberLazyListState()
                                val pullState = rememberPullToRefreshState()
                                com.music.streamx.ui.screens.HomeScreen(
                                    state = homeState,
                                    listState = homeListState,
                                    title = null,
                                    leadHero = false,
                                    currentSong = currentSong,
                                    isPlaying = isPlaying,
                                    onItemClick = { item, shelfTitle ->
                                        val vid = item.videoId
                                        val bid = item.browseId
                                        if (vid != null) {
                                            val shelves = (homeState as? UiState.Success)?.data.orEmpty()
                                            val shelfSongs = shelves.firstOrNull { it.title == shelfTitle }
                                                ?.items.orEmpty()
                                                .mapNotNull { entry ->
                                                    entry.videoId?.let { id ->
                                                        Song(
                                                            videoId = id,
                                                            title = entry.title,
                                                            artist = InnertubeParser.artistFromSubtitle(entry.subtitle),
                                                            thumbnailUrl = entry.thumbnailUrl,
                                                        )
                                                    }
                                                }
                                            val idx = shelfSongs.indexOfFirst { it.videoId == vid }.coerceAtLeast(0)
                                            if (shelfSongs.isNotEmpty()) controller.playFrom(shelfSongs, idx)
                                        } else if (bid != null) {
                                            controller.openDetail(bid, item.title, item.subtitle, item.thumbnailUrl)
                                        }
                                    },
                                    onRetry = { controller.loadHome() },
                                    refreshing = homeRefreshing,
                                    onRefresh = { controller.loadHome(refresh = true) },
                                    pullState = pullState,
                                    contentPadding = PaddingValues(vertical = 16.dp),
                                )
                            }

                            DesktopTab.SEARCH -> DesktopSearchView(controller, currentSong, isPlaying)

                            DesktopTab.STREAMX -> DesktopStreamXView(controller, currentSong, isPlaying)

                            DesktopTab.JAM -> DesktopJamView(controller)

                            DesktopTab.SETTINGS -> DesktopSettingsView(controller)
                        }
                    }
                }

                if (currentSong != null) {
                    DesktopBottomPlayer(
                        song = currentSong,
                        controller = controller,
                        isPlaying = isPlaying,
                        isLoading = isLoading,
                        durationMs = durationMs.takeIf { it > 0L } ?: currentSong.durationMillis(),
                        hasPrevious = queueIndex > 0,
                        hasNext = queueIndex + 1 < queue.size,
                        onExpand = { onShowNowPlaying(true) },
                    )
                }
            }

            if (notice != null) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = if (currentSong != null) 88.dp else 20.dp)
                        .clickable { controller.clearNotice() },
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    tonalElevation = 4.dp,
                ) {
                    Text(
                        text = notice.orEmpty(),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            if (showNowPlaying && currentSong != null) {
                BoxWithConstraints(
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    NowPlayingScreen(
                        song = currentSong,
                        playedBy = jamState.playback.startedByName,
                        isPlaying = isPlaying,
                        isLoading = isLoading,
                        position = controller.position,
                        durationMs = durationMs.takeIf { it > 0L } ?: currentSong.durationMillis(),
                        audioVersionSwitching = false,
                        qualityUpgraded = false,
                        queue = queue,
                        queueIndex = queueIndex,
                        hasPrevious = queueIndex > 0,
                        hasNext = queueIndex + 1 < queue.size,
                        repeatMode = repeatMode,
                        shuffleEnabled = shuffleEnabled,
                        autoplayEnabled = autoplayEnabled,
                        signedIn = false,
                        accountName = DesktopStore.jamNickname.collectAsState().value,
                        likeStatus = LikeStatus.INDIFFERENT,
                        onToggleLike = {},
                        onPlayPause = controller::togglePlayPause,
                        onNext = controller::next,
                        onPrevious = controller::previous,
                        onBlockedControl = { controller.postNotice("Only the Jam host can control playback.") },
                        onSeek = controller::seekTo,
                        onSeekFraction = controller::seekFraction,
                        onToggleShuffle = controller::toggleShuffle,
                        onCycleRepeat = controller::cycleRepeat,
                        onToggleAutoplay = controller::toggleAutoplay,
                        onJumpTo = { controller.jumpTo(it) },
                        onRemoveFromQueue = controller::removeFromQueue,
                        onMoveInQueue = controller::moveInQueue,
                        onClearQueue = controller::clearQueue,
                        onOpenMenu = {},
                        onOpenAlbum = { albumId ->
                            onShowNowPlaying(false)
                            controller.openDetail(albumId, currentSong.albumName ?: "Album", currentSong.artist, currentSong.thumbnailUrl)
                        },
                        onOpenArtist = { browseId, name ->
                            if (browseId != null) {
                                onShowNowPlaying(false)
                                controller.openDetail(browseId, name, "", null)
                            }
                        },
                        onOpenPlaybackSource = { onShowNowPlaying(false) },
                        onListenTogether = {
                            onShowNowPlaying(false)
                            selectedTab = DesktopTab.JAM
                        },
                        lyrics = lyrics,
                        lyricsSource = lyricsSource,
                        lyricsProviderStates = lyricsProviderStates,
                        onSelectLyricsProvider = {},
                        lyricsUnavailable = lyricsUnavailable,
                        lyricsOffsetOpen = false,
                        onDismissLyricsOffset = {},
                        windowWidth = maxWidth,
                        windowHeight = maxHeight,
                        onCollapse = { onShowNowPlaying(false) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopSidebar(
    selectedTab: DesktopTab,
    jamCode: String?,
    onSelectTab: (DesktopTab) -> Unit,
) {
    Column(
        modifier = Modifier
            .width(210.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "StreamX",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
        )
        DesktopTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                    .clickable { onSelectTab(tab) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    tab.icon,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    tab.label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (tab == DesktopTab.JAM && jamCode != null) {
                    Text(
                        jamCode,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopSearchView(
    controller: DesktopController,
    currentSong: Song?,
    isPlaying: Boolean,
) {
    val query by controller.searchQuery.collectAsState()
    val filter by controller.searchFilter.collectAsState()
    val results by controller.searchResults.collectAsState()
    val suggestions by controller.searchSuggestions.collectAsState()
    val sxResults by controller.streamxSearchResults.collectAsState()
    val listState = rememberLazyListState()
    var searchStreamx by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = controller::onSearchQueryChange,
                singleLine = true,
                placeholder = { Text("Search YouTube Music or StreamX") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { controller.submitSearch() }),
                modifier = Modifier
                    .weight(1f)
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.Enter) {
                            controller.submitSearch()
                            true
                        } else false
                    },
            )
            Button(onClick = { controller.submitSearch() }) { Text("Search") }
            OutlinedButton(onClick = { searchStreamx = !searchStreamx }) {
                Text(if (searchStreamx) "Source: StreamX" else "Source: YouTube")
            }
        }
        Spacer(Modifier.height(12.dp))
        if (searchStreamx) {
            when (val st = sxResults) {
                null -> Text("Search your StreamXBot Telegram library.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                is UiState.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                is UiState.Error -> MessageState(st.message, actionLabel = "Retry", onAction = { controller.submitSearch() })
                is UiState.Success -> {
                    if (st.data.isEmpty()) {
                        Text("No StreamX tracks found.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            itemsIndexed(st.data, key = { idx, s -> "${s.videoId}#$idx" }) { idx, song ->
                                SongRow(
                                    song = song,
                                    onClick = { controller.playFrom(st.data, idx) },
                                    isCurrent = currentSong?.videoId == song.videoId,
                                    isPlaying = isPlaying,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            com.music.streamx.ui.screens.SearchScreen(
                query = query,
                onQueryChange = controller::onSearchQueryChange,
                filter = filter,
                currentSong = currentSong,
                isPlaying = isPlaying,
                onFilterChange = controller::onSearchFilterChange,
                results = results,
                loadingMore = false,
                onLoadMore = {},
                listState = listState,
                scrollResetTrigger = 0,
                focusRequested = false,
                onFocusHandled = {},
                onSongClick = { songs, idx -> controller.playFrom(songs, idx) },
                onSongLongPress = { controller.playNext(it) },
                onSongSwipe = { controller.addToQueue(it) },
                onTopResultPlay = { controller.playFrom(listOf(it), 0) },
                onTopResultPlaylist = { controller.addToQueue(it) },
                onBrowseClick = controller::openDetail,
                history = emptyList(),
                suggestions = suggestions,
                typeaheadResults = emptyList(),
                onSubmit = { controller.submitSearch() },
                onSuggestionClick = { controller.submitSearch(it) },
                onHistoryClick = {},
                onHistoryRemove = {},
                onHistoryClear = {},
                contentPadding = PaddingValues(bottom = 16.dp),
                topPadding = 0.dp,
                showField = false,
            )
        }
    }
}

@Composable
private fun DesktopStreamXView(
    controller: DesktopController,
    currentSong: Song?,
    isPlaying: Boolean,
) {
    val state by controller.streamxTracks.collectAsState()
    val serverUrl by DesktopStore.streamxServerUrl.collectAsState()
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("StreamX Library", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(serverUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = controller::loadStreamxLibrary) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
            }
        }
        Spacer(Modifier.height(12.dp))
        when (val st = state) {
            is UiState.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            is UiState.Error -> MessageState(st.message, actionLabel = "Retry", onAction = controller::loadStreamxLibrary)
            is UiState.Success -> {
                if (st.data.isEmpty()) {
                    Text("No tracks returned by server.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    LazyColumn(Modifier.fillMaxSize()) {
                        itemsIndexed(st.data, key = { idx, s -> "${s.videoId}#$idx" }) { idx, song ->
                            SongRow(
                                song = song,
                                onClick = { controller.playFrom(st.data, idx) },
                                onLongPress = { controller.playNext(song) },
                                isCurrent = currentSong?.videoId == song.videoId,
                                isPlaying = isPlaying,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopDetailView(
    detail: DesktopDetail,
    currentSong: Song?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlay: (List<Song>, Int) -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Column {
                Text(detail.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                if (detail.subtitle.isNotBlank()) {
                    Text(detail.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        when (val st = detail.state) {
            is UiState.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            is UiState.Error -> MessageState(st.message, actionLabel = "Back", onAction = onBack)
            is UiState.Success -> LazyColumn(Modifier.fillMaxSize()) {
                itemsIndexed(st.data, key = { idx, s -> "${s.videoId}#$idx" }) { idx, song ->
                    SongRow(
                        song = song,
                        onClick = { onPlay(st.data, idx) },
                        isCurrent = currentSong?.videoId == song.videoId,
                        isPlaying = isPlaying,
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopJamView(controller: DesktopController) {
    val jam by DesktopJam.state.collectAsState()
    val nickname by DesktopStore.jamNickname.collectAsState()
    val jamUrl by DesktopStore.jamServerUrl.collectAsState()
    var joinCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Listen Together (Jam)", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Server: $jamUrl · You: $nickname", color = MaterialTheme.colorScheme.onSurfaceVariant)

        if (!jam.inParty) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            DesktopJam.createParty().onFailure { controller.postNotice(it.message ?: "Failed to create party") }
                            busy = false
                        }
                    },
                ) { Text("Create Jam") }
                OutlinedTextField(
                    value = joinCode,
                    onValueChange = { joinCode = it.uppercase().take(8) },
                    label = { Text("Room code") },
                    singleLine = true,
                    modifier = Modifier.width(180.dp),
                )
                OutlinedButton(
                    enabled = !busy && joinCode.isNotBlank(),
                    onClick = {
                        busy = true
                        scope.launch {
                            DesktopJam.joinParty(joinCode).onFailure { controller.postNotice(it.message ?: "Failed to join party") }
                            busy = false
                        }
                    },
                ) { Text("Join") }
            }
        } else {
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Room: ${jam.code}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "${jam.connection.name.lowercase()} · RTT ${jam.roundTripMs} ms",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(onClick = { scope.launch { DesktopJam.leaveParty() } }) { Text("Leave") }
                    }
                    if (jam.you?.isHost == true) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Host-only controls", modifier = Modifier.weight(1f))
                            Switch(
                                checked = jam.hostOnlyControl,
                                onCheckedChange = { DesktopJam.setHostOnlyControl(it) },
                            )
                        }
                    }
                    HorizontalDivider()
                    Text("Members (${jam.members.size}/${jam.maxMembers})", fontWeight = FontWeight.SemiBold)
                    jam.members.forEach { member ->
                        Text(
                            buildString {
                                append(member.displayName.ifBlank { "Listener" })
                                if (member.isHost) append(" (Host)")
                                if (!member.connected) append(" · reconnecting")
                            },
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        jam.error?.let { err ->
            Text(err, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun DesktopSettingsView(controller: DesktopController) {
    val savedStreamxUrl by DesktopStore.streamxServerUrl.collectAsState()
    val savedJamUrl by DesktopStore.jamServerUrl.collectAsState()
    val savedNickname by DesktopStore.jamNickname.collectAsState()
    val savedToken by DesktopStore.streamxToken.collectAsState()
    val darkTheme by DesktopStore.darkTheme.collectAsState()
    val cacheLimit by DesktopStore.cacheLimitBytes.collectAsState()

    var streamxUrl by remember(savedStreamxUrl) { mutableStateOf(savedStreamxUrl) }
    var jamUrl by remember(savedJamUrl) { mutableStateOf(savedJamUrl) }
    var nickname by remember(savedNickname) { mutableStateOf(savedNickname) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var authBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item { Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Dark theme", modifier = Modifier.weight(1f))
                Switch(checked = darkTheme, onCheckedChange = DesktopStore::setDarkTheme)
            }
        }
        item {
            OutlinedTextField(
                value = nickname,
                onValueChange = { nickname = it },
                label = { Text("Jam nickname") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            OutlinedTextField(
                value = streamxUrl,
                onValueChange = { streamxUrl = it },
                label = { Text("StreamXBot server URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            OutlinedTextField(
                value = jamUrl,
                onValueChange = { jamUrl = it },
                label = { Text("Jam server URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = {
                    DesktopStore.setJamNickname(nickname)
                    DesktopStore.setStreamxServerUrl(streamxUrl)
                    DesktopStore.setJamServerUrl(jamUrl)
                    controller.loadStreamxLibrary()
                    controller.postNotice("Saved server settings")
                }) { Text("Save & Reload") }
            }
        }
        item {
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))
            Text(
                if (savedToken.isNotBlank()) "StreamXBot Auth (Token saved)" else "StreamXBot Auth (Optional)",
                fontWeight = FontWeight.SemiBold,
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username (blank = server password)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.weight(1f),
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    enabled = !authBusy && password.isNotBlank(),
                    onClick = {
                        authBusy = true
                        scope.launch {
                            runCatching {
                                StreamXServerClient.authenticate(
                                    baseUrl = streamxUrl,
                                    username = username,
                                    password = password,
                                    serverPasswordOnly = username.isBlank(),
                                )
                            }.onSuccess { tok ->
                                DesktopStore.setStreamxToken(tok)
                                password = ""
                                controller.loadStreamxLibrary()
                                controller.postNotice("Authenticated with StreamXBot")
                            }.onFailure {
                                controller.postNotice(it.message ?: "Login failed")
                            }
                            authBusy = false
                        }
                    },
                ) { Text("Sign in to StreamXBot") }
                if (savedToken.isNotBlank()) {
                    TextButton(onClick = {
                        DesktopStore.setStreamxToken("")
                        controller.loadStreamxLibrary()
                    }) { Text("Clear token") }
                }
            }
        }
        item {
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))
            val gb = cacheLimit / (1024L * 1024 * 1024)
            Text("Audio cache limit: ${gb.coerceAtLeast(1)} GB (${DesktopStore.cacheDir.absolutePath})", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1L, 5L, 10L).forEach { sizeGb ->
                    OutlinedButton(onClick = { DesktopStore.setCacheLimitBytes(sizeGb * 1024L * 1024 * 1024) }) {
                        Text("${sizeGb} GB")
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopBottomPlayer(
    song: Song,
    controller: DesktopController,
    isPlaying: Boolean,
    isLoading: Boolean,
    durationMs: Long,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onExpand: () -> Unit,
) {
    val volume by DesktopStore.volume.collectAsState()
    val posMs = controller.position.positionMs
    var dragFraction by remember(song.videoId) { mutableStateOf<Float?>(null) }
    val progress = dragFraction ?: if (durationMs > 0L) (posMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth().height(76.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.width(260.dp).clickable(onClick = onExpand),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AsyncImage(
                    model = song.artworkAt(ROW_ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                )
                Column(Modifier.weight(1f)) {
                    Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(
                        song.artist,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = controller::previous, enabled = hasPrevious || posMs > 3_500L) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous")
                }
                Box(
                    modifier = Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary)
                        .clickable(onClick = controller::togglePlayPause),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    } else {
                        Icon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
                IconButton(onClick = controller::next, enabled = hasNext) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next")
                }
            }

            Text(formatTime(posMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(
                value = progress,
                onValueChange = { dragFraction = it },
                onValueChangeFinished = {
                    dragFraction?.let { controller.seekFraction(it) }
                    dragFraction = null
                },
                modifier = Modifier.weight(1f),
            )
            Text(formatTime(durationMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Icon(Icons.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(
                value = volume,
                onValueChange = {
                    DesktopStore.setVolume(it)
                    controller.engine.setVolume(it)
                },
                modifier = Modifier.width(100.dp),
            )
        }
    }
}

private fun formatTime(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(total / 60L, total % 60L)
}
