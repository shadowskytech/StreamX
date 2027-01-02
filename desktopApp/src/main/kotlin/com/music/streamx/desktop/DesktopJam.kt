package com.music.streamx.desktop

import com.music.streamx.data.Http
import com.music.streamx.data.listentogether.ApiError
import com.music.streamx.data.listentogether.PartyMember
import com.music.streamx.data.listentogether.PartyMembership
import com.music.streamx.data.listentogether.PartyPlayback
import com.music.streamx.data.listentogether.PartyQueue
import com.music.streamx.data.listentogether.PartySnapshot
import com.music.streamx.data.listentogether.PartyTrack
import com.music.streamx.data.listentogether.ServerClock
import com.music.streamx.data.model.QueueTier
import com.music.streamx.data.model.Song
import com.music.streamx.data.model.durationMillis
import com.music.streamx.ui.player.PartyUi
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Protocol
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Listen Together (Jam) REST + WebSocket client for Desktop using shared [ServerClock] and [PartyModels].
 */
object DesktopJam {
    enum class Connection { OFFLINE, CONNECTING, LIVE }

    data class State(
        val code: String? = null,
        val you: PartyMember? = null,
        val members: List<PartyMember> = emptyList(),
        val maxMembers: Int = 5,
        val hostOnlyControl: Boolean = false,
        val playback: PartyPlayback = PartyPlayback(),
        val queue: PartyQueue = PartyQueue(),
        val connection: Connection = Connection.OFFLINE,
        val clockSynced: Boolean = false,
        val roundTripMs: Long = 0,
        val error: String? = null,
    ) {
        val inParty: Boolean get() = code != null
        val controlsLocked: Boolean get() = inParty && hostOnlyControl && you?.isHost != true
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val http = HttpClient(OkHttp) {
        engine {
            config {
                readTimeout(0, TimeUnit.MILLISECONDS)
                connectTimeout(15, TimeUnit.SECONDS)
                pingInterval(20, TimeUnit.SECONDS)
                retryOnConnectionFailure(true)
                connectionPool(Http.client.connectionPool)
                dispatcher(Http.client.dispatcher)
                protocols(listOf(Protocol.HTTP_1_1))
            }
        }
        install(ContentNegotiation) { json(json) }
        install(HttpTimeout)
        install(WebSockets)
        expectSuccess = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clock = ServerClock()
    private val switchMutex = Mutex()

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    val partyUi: StateFlow<PartyUi> = _state.map { s ->
        PartyUi(
            inParty = s.inParty,
            controlsLocked = s.controlsLocked,
            members = s.members,
            you = s.you,
            code = s.code,
        )
    }.stateIn(scope, SharingStarted.Eagerly, PartyUi())

    @Volatile
    private var token: String? = null

    @Volatile
    private var activeServerBase: String? = null

    @Volatile
    private var socketJob: Job? = null

    @Volatile
    private var session: DefaultClientWebSocketSession? = null

    @Volatile
    private var lastPongAtMs = 0L

    private fun guestUserId(): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("guest:${DesktopStore.deviceId}".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    suspend fun createParty(): Result<String> = switchMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val base = DesktopStore.jamServerUrl.value.trim().trimEnd('/')
                val membership = postJoin(
                    "$base/api/parties",
                    DesktopStore.jamNickname.value,
                )
                activateMembership(base, membership)
                membership.code
            }
        }
    }

    suspend fun joinParty(rawCode: String): Result<String> = switchMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val code = rawCode.trim().uppercase()
                require(code.isNotEmpty()) { "Enter a party code" }
                val base = DesktopStore.jamServerUrl.value.trim().trimEnd('/')
                val membership = postJoin(
                    "$base/api/parties/$code/join",
                    DesktopStore.jamNickname.value,
                )
                activateMembership(base, membership)
                membership.code
            }
        }
    }

    suspend fun leaveParty(exitError: String? = null) = switchMutex.withLock {
        withContext(Dispatchers.IO) {
            val code = _state.value.code
            val held = token
            val base = activeServerBase
            socketJob?.cancel()
            socketJob = null
            session = null
            clock.reset()
            token = null
            activeServerBase = null
            _state.value = State(error = exitError)
            if (code != null && held != null && base != null) {
                runCatching {
                    http.post("$base/api/parties/$code/leave") {
                        header("Authorization", "Bearer $held")
                    }
                }
            }
        }
    }

    private suspend fun activateMembership(base: String, membership: PartyMembership) {
        val oldCode = _state.value.code
        val oldToken = token
        val oldBase = activeServerBase
        withContext(NonCancellable) {
            if (oldCode != null && oldToken != null && oldBase != null &&
                (oldBase != base || !oldCode.equals(membership.code, ignoreCase = true))
            ) {
                scope.launch {
                    runCatching {
                        http.post("$oldBase/api/parties/$oldCode/leave") {
                            header("Authorization", "Bearer $oldToken")
                        }
                    }
                }
            }
            socketJob?.cancel()
            socketJob = null
            session = null
            clock.reset()
            activeServerBase = base
            token = membership.token
            _state.value = State(
                code = membership.code,
                you = membership.you,
                members = membership.party.members,
                maxMembers = membership.party.maxMembers,
                hostOnlyControl = membership.party.hostOnlyControl,
                playback = membership.party.playback,
                queue = membership.party.queue,
                connection = Connection.CONNECTING,
            )
        }
        socketJob = scope.launch { runSocketLoop() }
    }

    private suspend fun postJoin(url: String, nickname: String): PartyMembership {
        val body = buildJsonObject {
            put("userId", guestUserId())
            put("deviceId", DesktopStore.deviceId)
            put("displayName", nickname.ifBlank { "Desktop" })
        }
        val response = http.post(url) {
            contentType(ContentType.Application.Json)
            setBody(body.toString())
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            val apiError = runCatching { json.decodeFromString(ApiError.serializer(), text) }.getOrNull()
            error(apiError?.message?.ifBlank { null } ?: "Jam request failed (${response.status.value})")
        }
        return json.decodeFromString(PartyMembership.serializer(), text)
    }

    fun partyPositionMs(): Long? {
        val playback = _state.value.playback
        val track = playback.track ?: return null
        if (!playback.isPlaying) return playback.positionMs
        val serverNow = clock.serverNowMs() ?: return playback.positionMs
        val elapsed = (serverNow - playback.anchorMs).coerceAtLeast(0L)
        val pos = playback.positionMs + elapsed
        return track.durationMs?.let { minOf(pos, it) } ?: pos
    }

    fun msUntilStart(): Long {
        val playback = _state.value.playback
        if (!playback.isPlaying) return 0L
        val serverNow = clock.serverNowMs() ?: return 0L
        return (playback.anchorMs - serverNow).coerceAtLeast(0L)
    }

    fun play(positionMs: Long? = null) = control("play") { positionMs?.let { put("positionMs", it) } }

    fun pause(positionMs: Long? = null) = control("pause") { positionMs?.let { put("positionMs", it) } }

    fun seek(positionMs: Long) = control("seek") { put("positionMs", positionMs) }

    fun next() = control("next") {}

    fun previous() = control("previous") {}

    fun setTrack(song: Song, positionMs: Long = 0L, isPlaying: Boolean = true) = control("setTrack") {
        put("track", json.encodeToJsonElement(PartyTrack.serializer(), song.toPartyTrack()))
        put("positionMs", positionMs)
        put("isPlaying", isPlaying)
    }

    fun setQueue(songs: List<Song>, index: Int) = control("setQueue") {
        val list = songs.map { it.toPartyTrack() }
        put("queue", json.encodeToJsonElement(ListSerializer(PartyTrack.serializer()), list))
        put("queueIndex", index)
    }

    fun queueAdd(songs: List<Song>, playNext: Boolean = false) = control("queueAdd") {
        val list = songs.map { it.toPartyTrack() }
        put("tracks", json.encodeToJsonElement(ListSerializer(PartyTrack.serializer()), list))
        put("playNext", playNext)
    }

    fun queueRemove(videoId: String) = control("queueRemove") { put("videoId", videoId) }

    fun queueClear() = control("queueClear") {}

    fun queueMove(fromIndex: Int, toIndex: Int, videoId: String? = null) = control("queueMove") {
        put("fromIndex", fromIndex)
        put("toIndex", toIndex)
        if (videoId != null) put("videoId", videoId)
    }

    fun setHostOnlyControl(enabled: Boolean) = control("setHostOnlyControl") { put("enabled", enabled) }

    private fun control(action: String, fill: JsonObjectBuilder.() -> Unit) {
        val frame = buildJsonObject {
            put("type", "control")
            put("action", action)
            fill()
        }
        send(frame.toString())
    }

    private fun send(raw: String) {
        val ws = session ?: return
        scope.launch { runCatching { ws.send(Frame.Text(raw)) } }
    }

    private suspend fun runSocketLoop() {
        var backoffMs = 1_000L
        while (currentCoroutineContext().isActive) {
            val code = _state.value.code ?: return
            val held = token ?: return
            val base = activeServerBase ?: return
            val wsUrl = when {
                base.startsWith("https://") -> "wss://${base.removePrefix("https://")}/ws/parties/$code"
                base.startsWith("http://") -> "ws://${base.removePrefix("http://")}/ws/parties/$code"
                else -> "wss://$base/ws/parties/$code"
            }
            try {
                _state.update { it.copy(connection = Connection.CONNECTING) }
                http.webSocket(
                    urlString = wsUrl,
                    request = { header("Authorization", "Bearer $held") },
                ) {
                    session = this
                    lastPongAtMs = clock.nowMs()
                    backoffMs = 1_000L
                    _state.update { it.copy(connection = Connection.LIVE, error = null) }
                    launch { pingLoop() }
                    launch { reportLoop() }
                    for (frame in incoming) {
                        if (frame is Frame.Text) onFrame(frame.readText())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Reconnect with backoff.
            } finally {
                session = null
            }
            if (!currentCoroutineContext().isActive) return
            clock.reset()
            _state.update { it.copy(connection = Connection.CONNECTING, clockSynced = false) }
            delay(backoffMs / 2 + Random.nextLong(backoffMs + 1))
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        }
    }

    private suspend fun DefaultClientWebSocketSession.pingLoop() {
        repeat(4) {
            sendPing()
            delay(300L)
        }
        while (true) {
            delay(15_000L)
            if (clock.nowMs() - lastPongAtMs > 45_000L) {
                runCatching { close(CloseReason(CloseReason.Codes.GOING_AWAY, "pong_timeout")) }
                return
            }
            sendPing()
        }
    }

    private suspend fun DefaultClientWebSocketSession.sendPing() {
        val frame = buildJsonObject {
            put("type", "ping")
            put("clientMs", clock.nowMs())
        }
        runCatching { send(Frame.Text(frame.toString())) }
    }

    private suspend fun DefaultClientWebSocketSession.reportLoop() {
        while (true) {
            delay(5_000L)
            val pos = partyPositionMs() ?: continue
            val frame = buildJsonObject {
                put("type", "report")
                put("positionMs", pos)
                put("isPlaying", _state.value.playback.isPlaying)
            }
            runCatching { send(Frame.Text(frame.toString())) }
        }
    }

    private fun onFrame(text: String) {
        val received = clock.nowMs()
        val frame = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        when (frame["type"]?.jsonPrimitive?.contentOrNull) {
            "welcome" -> {
                val party = frame["party"]?.let {
                    runCatching { json.decodeFromJsonElement(PartySnapshot.serializer(), it) }.getOrNull()
                } ?: return
                val you = frame["you"]?.let {
                    runCatching { json.decodeFromJsonElement(PartyMember.serializer(), it) }.getOrNull()
                }
                _state.update {
                    it.copy(
                        code = party.code,
                        you = you ?: it.you,
                        members = party.members,
                        maxMembers = party.maxMembers,
                        hostOnlyControl = party.hostOnlyControl,
                        playback = party.playback,
                        queue = party.queue,
                        connection = Connection.LIVE,
                        error = null,
                    )
                }
            }

            "pong" -> {
                lastPongAtMs = received
                val sentAt = frame["clientMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: return
                val serverMs = frame["serverMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: return
                clock.record(sentAt, serverMs, received)
                _state.update { it.copy(clockSynced = clock.synced, roundTripMs = clock.roundTripMs) }
            }

            "state" -> {
                val playback = frame["playback"]?.let {
                    runCatching { json.decodeFromJsonElement(PartyPlayback.serializer(), it) }.getOrNull()
                } ?: return
                if (playback.seq < _state.value.playback.seq) return
                _state.update { it.copy(playback = playback) }
                if (playback.queueSeq != _state.value.queue.seq) {
                    send(buildJsonObject { put("type", "syncQueue") }.toString())
                }
            }

            "queue" -> {
                val queue = frame["queue"]?.let {
                    runCatching { json.decodeFromJsonElement(PartyQueue.serializer(), it) }.getOrNull()
                } ?: return
                if (queue.seq < _state.value.queue.seq) return
                _state.update { it.copy(queue = queue) }
            }

            "members" -> {
                val members = frame["members"]?.let {
                    runCatching {
                        json.decodeFromJsonElement(ListSerializer(PartyMember.serializer()), it)
                    }.getOrNull()
                } ?: return
                val maxMembers = frame["maxMembers"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                    ?: _state.value.maxMembers
                val hostOnly = frame["hostOnlyControl"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
                    ?: _state.value.hostOnlyControl
                _state.update { current ->
                    current.copy(
                        members = members,
                        maxMembers = maxMembers,
                        hostOnlyControl = hostOnly,
                        you = current.you?.let { mine -> members.firstOrNull { it.memberId == mine.memberId } }
                            ?: current.you,
                    )
                }
            }

            "error" -> {
                val reason = frame["error"]?.jsonPrimitive?.contentOrNull
                val message = frame["message"]?.jsonPrimitive?.contentOrNull
                _state.update { it.copy(error = message) }
                if (reason == "bad_token" || reason == "no_such_party") {
                    scope.launch { leaveParty(message) }
                }
            }

            "bye" -> {
                val reason = frame["reason"]?.jsonPrimitive?.contentOrNull
                val message = frame["message"]?.jsonPrimitive?.contentOrNull
                val exitMessage = message ?: when (reason) {
                    "kicked" -> "Removed from party by host."
                    "expired" -> "Party ended."
                    else -> null
                }
                scope.launch { leaveParty(exitMessage) }
            }
        }
    }
}

internal fun Song.toPartyTrack(knownDurationMs: Long = 0L): PartyTrack = PartyTrack(
    videoId = videoId,
    title = title,
    artist = artist,
    thumbnailUrl = thumbnailUrl,
    durationMs = knownDurationMs.takeIf { it > 0L } ?: durationMillis().takeIf { it > 0L },
    fromAutoplay = fromAutoplay,
)

internal fun PartyTrack.toSong(): Song = Song(
    videoId = videoId,
    title = title,
    artist = artist,
    thumbnailUrl = thumbnailUrl,
    durationText = durationMs?.let { ms ->
        val total = ms / 1000L
        "%d:%02d".format(total / 60L, total % 60L)
    },
    queueTier = if (fromAutoplay) QueueTier.AUTOPLAY else QueueTier.USER_QUEUE,
)
