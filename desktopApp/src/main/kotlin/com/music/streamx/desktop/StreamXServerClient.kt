package com.music.streamx.desktop

import com.music.streamx.data.Http
import com.music.streamx.data.model.HomeShelf
import com.music.streamx.data.model.ShelfItem
import com.music.streamx.data.model.Song
import com.music.streamx.data.sources.SourceTrackKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Lightweight desktop client for a StreamXBot (StreamGO) music server.
 */
object StreamXServerClient {
    const val SOURCE_ID = "streamx"
    private val json = Json { ignoreUnknownKeys = true }

    data class StreamTarget(
        val url: String,
        val headers: Map<String, String>,
    )

    fun toTrackKey(trackId: String): String =
        "${SourceTrackKeys.PREFIX}$SOURCE_ID${SourceTrackKeys.SEPARATOR}$trackId"

    fun parseTrackId(videoId: String): String? =
        SourceTrackKeys.parse(videoId)?.takeIf { it.first == SOURCE_ID }?.second

    fun isServerTrack(videoId: String): Boolean = parseTrackId(videoId) != null

    fun streamTarget(baseUrl: String, token: String, trackId: String): StreamTarget {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val headers = buildMap {
            if (token.isNotBlank()) put("Authorization", "Bearer $token")
            put("X-StreamX-Client", "android-native")
        }
        return StreamTarget("$cleanBase/tracks/$trackId/stream", headers)
    }

    suspend fun authenticate(
        baseUrl: String,
        username: String,
        password: String,
        serverPasswordOnly: Boolean = false,
    ): String {
        val path = if (serverPasswordOnly) listOf("auth", "password") else listOf("auth", "login")
        val body = buildJsonObject {
            put("password", password)
            if (!serverPasswordOnly) put("username", username.trim())
        }
        val response = requestJson(baseUrl, "", path, method = "POST", body = body)
        return response["token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: error("Server did not return a session token")
    }

    suspend fun fetchTracks(baseUrl: String, token: String, limit: Int = 40): List<Song> {
        val response = requestJson(baseUrl, token, listOf("tracks"), mapOf("limit" to limit.toString()))
        return parseTrackList(baseUrl, response)
    }

    suspend fun fetchRandomTracks(baseUrl: String, token: String, limit: Int = 20): List<Song> {
        val response = requestJson(baseUrl, token, listOf("tracks", "random"), mapOf("limit" to limit.toString()))
        return parseTrackList(baseUrl, response)
    }

    suspend fun searchTracks(baseUrl: String, token: String, query: String): List<Song> {
        val response = requestJson(
            baseUrl,
            token,
            listOf("search"),
            mapOf("q" to query, "limit" to "40"),
        )
        return parseTrackList(baseUrl, response)
    }

    suspend fun fetchHomeShelves(baseUrl: String, token: String): List<HomeShelf> {
        val recent = fetchTracks(baseUrl, token, limit = 25)
        val shuffle = runCatching { fetchRandomTracks(baseUrl, token, limit = 20) }.getOrDefault(emptyList())
        return buildList {
            if (recent.isNotEmpty()) {
                add(HomeShelf("Latest on StreamX", recent.map { it.toShelfItem() }))
            }
            if (shuffle.isNotEmpty()) {
                add(HomeShelf("On shuffle", shuffle.map { it.toShelfItem() }))
            }
        }
    }

    suspend fun warmTrack(baseUrl: String, token: String, trackId: String) {
        runCatching {
            requestJson(baseUrl, token, listOf("tracks", trackId, "warm"))
        }.onFailure { if (it is CancellationException) throw it }
    }

    private fun Song.toShelfItem(): ShelfItem = ShelfItem(
        title = title,
        subtitle = artist,
        thumbnailUrl = thumbnailUrl,
        videoId = videoId,
        browseId = null,
    )

    private fun parseTrackList(baseUrl: String, root: JsonObject): List<Song> {
        val array = (root["items"] as? JsonArray)
            ?: (root["tracks"] as? JsonArray)
            ?: (root["results"] as? JsonArray)
            ?: return emptyList()
        return array.mapNotNull { element ->
            runCatching { parseSong(baseUrl, element.jsonObject) }.getOrNull()
        }
    }

    private fun parseSong(baseUrl: String, obj: JsonObject): Song {
        val track = (obj["track"] as? JsonObject)?.takeIf { it.isNotEmpty() } ?: obj
        val audio = (track["audio"] as? JsonObject)?.takeIf { it.isNotEmpty() } ?: track
        val id = track.str("id").ifBlank { track.str("_id") }.ifBlank { track.str("track_id") }
        require(id.isNotBlank()) { "Track missing id" }
        val seconds = audio.int("duration_sec") ?: 0
        val codec = audio.str("codec").ifBlank { audio.str("codec_name") }.lowercase(Locale.ROOT)
        val lossless = codec.contains("flac") || codec.contains("alac") || codec == "wav"
        return Song(
            videoId = toTrackKey(id),
            title = audio.str("title").ifBlank { track.str("title") }.ifBlank { "Untitled" },
            artist = audio.str("artist").ifBlank { audio.str("performer") }.ifBlank { "Unknown Artist" },
            thumbnailUrl = resolveArtwork(baseUrl, track),
            durationText = if (seconds > 0) String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60) else null,
            albumName = audio.str("album").ifBlank { null },
            sourceQuality = if (lossless) "LOSSLESS" else "HIGH",
        )
    }

    private fun resolveArtwork(baseUrl: String, track: JsonObject): String? {
        val base = baseUrl.trim().trimEnd('/').plus("/").toHttpUrlOrNull() ?: return null
        val audio = track["audio"] as? JsonObject
        val candidates = listOf(
            track.str("cloudflare_cover_url"),
            track.str("cover_url"),
            track.str("normal_thumbnail"),
            track.str("thumbnail_url"),
            audio?.str("cover_url").orEmpty(),
        )
        return candidates.asSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { base.resolve(it)?.toString() }
            .firstOrNull { !it.contains("/covers/user-playlist/") }
    }

    private suspend fun requestJson(
        baseUrl: String,
        token: String,
        path: List<String>,
        query: Map<String, String> = emptyMap(),
        method: String = "GET",
        body: JsonObject? = null,
    ): JsonObject = withContext(Dispatchers.IO) {
        val base = baseUrl.trim().trimEnd('/').plus("/").toHttpUrlOrNull()
            ?: error("Invalid StreamX server URL: $baseUrl")
        val url = base.newBuilder().apply {
            path.forEach(::addPathSegment)
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
        if (token.isNotBlank()) reqBuilder.header("Authorization", "Bearer $token")
        if (method != "GET") {
            reqBuilder.method(method, (body?.toString() ?: "{}").toRequestBody("application/json".toMediaType()))
        }
        val response = suspendCancellableCoroutine<Response> { cont ->
            val call = Http.client.newCall(reqBuilder.build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isCancelled) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    cont.resume(response) { _, value, _ -> value.close() }
                }
            })
        }
        response.use { res ->
            val text = res.body?.string().orEmpty()
            val parsed = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            if (!res.isSuccessful) {
                val msg = parsed?.str("error")?.ifBlank { null }
                    ?: parsed?.str("detail")?.ifBlank { null }
                    ?: "HTTP ${res.code}"
                error(msg)
            }
            parsed ?: JsonObject(emptyMap())
        }
    }

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull
}
