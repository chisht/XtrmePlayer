package app.xtrmeplayer.net

import app.xtrmeplayer.data.Category
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.Credentials
import app.xtrmeplayer.data.Episode
import app.xtrmeplayer.data.MediaItem
import app.xtrmeplayer.data.Programme
import app.xtrmeplayer.data.text
import app.xtrmeplayer.data.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.BufferedInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class XtreamException(message: String, cause: Throwable? = null) : IOException(message, cause)

class XtreamClient(
    val credentials: Credentials,
    private val http: OkHttpClient = defaultHttp(),
) {
    // A playlist provider has no API server: its links are stored with the channels.
    val server: HttpUrl = if (credentials.isPlaylist) "http://localhost/".toHttpUrl() else normalizeServer(credentials.server)
    internal val httpClient = http
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun account(): JsonObject = requestObject(null)
    suspend fun liveCategories() = categories("get_live_categories")
    suspend fun vodCategories() = categories("get_vod_categories")
    suspend fun seriesCategories() = categories("get_series_categories")
    suspend fun liveStreams(): List<Channel> = streamObjects("get_live_streams", ::channelFrom)
    suspend fun vodStreams(): List<MediaItem> = streamObjects("get_vod_streams", ::movieFrom)
    suspend fun series(): List<MediaItem> = streamObjects("get_series", ::seriesFrom)

    /** Per-channel guide from the provider API; used when the XMLTV guide has nothing for a channel. */
    /**
     * The provider's archive listing for a channel: what aired recently, with the provider's own flag for what can be
     * replayed. Many providers' XMLTV guide has nothing for past programmes, so catch-up needs this.
     */
    suspend fun archiveEpg(streamId: String): List<Programme> {
        val root = request("get_simple_data_table", mapOf("stream_id" to streamId)) as? JsonObject ?: return emptyList()
        return (root["epg_listings"]?.asArray() ?: emptyList()).mapNotNull { entry ->
            val item = entry as? JsonObject ?: return@mapNotNull null
            if (item.value("has_archive") == "0") return@mapNotNull null
            val start = item.value("start_timestamp").toLongOrNull()?.times(1000) ?: return@mapNotNull null
            val stop = item.value("stop_timestamp").toLongOrNull()?.times(1000) ?: return@mapNotNull null
            val title = decodeText(item.value("title"))
            if (title.isBlank()) null else Programme(streamId, start, stop, app.xtrmeplayer.data.EpgTitle.clean(title), decodeText(item.value("description")))
        }.sortedBy { it.start }
    }

    suspend fun shortEpg(streamId: String, limit: Int = 4): List<Programme> {
        val root = request("get_short_epg", mapOf("stream_id" to streamId, "limit" to limit.toString())) as? JsonObject
            ?: return emptyList()
        return (root["epg_listings"]?.asArray() ?: emptyList()).mapNotNull { entry ->
            val item = entry as? JsonObject ?: return@mapNotNull null
            val start = item.value("start_timestamp").toLongOrNull()?.times(1000) ?: return@mapNotNull null
            val stop = item.value("stop_timestamp").toLongOrNull()?.times(1000) ?: (start + 30 * 60_000L)
            val title = decodeText(item.value("title"))
            if (title.isBlank()) null else Programme(streamId, start, stop, app.xtrmeplayer.data.EpgTitle.clean(title), decodeText(item.value("description")))
        }.sortedBy { it.start }
    }

    /**
     * Listing texts are normally Base64, but some panels send them plain. The lenient (MIME) decoder skips characters that
     * are not Base64, which turned "Evening News" into garbage, so only real Base64 holding valid UTF-8 is decoded.
     */
    private fun decodeText(value: String): String = try {
        val bytes = java.util.Base64.getDecoder().decode(value.filterNot { it == '\n' || it == '\r' }.trim())
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString().trim() // reports invalid UTF-8 instead of replacing it
    } catch (_: IllegalArgumentException) { value.trim() } catch (_: java.nio.charset.CharacterCodingException) { value.trim() }

    /** Plot, cast, trailer and so on for a movie ("movies") or a series ("series"). Fields the provider leaves out stay empty. */
    suspend fun details(kind: String, id: String): app.xtrmeplayer.data.MediaDetails {
        val root = if (kind == "movies") requestObject("get_vod_info", mapOf("vod_id" to id)) else requestObject("get_series_info", mapOf("series_id" to id))
        val info = root["info"] as? JsonObject ?: return app.xtrmeplayer.data.MediaDetails()
        val backdrop = (info["backdrop_path"] as? JsonArray)?.firstOrNull()?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            ?: info.value("backdrop_path", "backdrop")
        val seconds = info.value("duration_secs").toLongOrNull()
        val runtime = info.value("duration").ifBlank { if (seconds != null && seconds > 0) "${seconds / 60} min" else "" }
        return app.xtrmeplayer.data.MediaDetails(
            plot = info.value("plot", "description", "overview"),
            cast = info.value("cast", "actors"),
            director = info.value("director"),
            genre = info.value("genre"),
            year = Regex("(19|20)\\d\\d").find(info.value("releasedate", "releaseDate", "release_date", "year"))?.value.orEmpty(),
            rating = info.value("rating"),
            runtime = runtime,
            trailer = info.value("youtube_trailer", "trailer"),
            backdrop = backdrop.orEmpty().takeIf { it.startsWith("http") }.orEmpty(),
            poster = info.value("movie_image", "cover").takeIf { it.startsWith("http") }.orEmpty(),
        )
    }

    suspend fun seriesInfo(seriesId: String): List<Episode> {
        val root = requestObject("get_series_info", mapOf("series_id" to seriesId))
        // Normally an object keyed by season number. PHP writes it as a plain array when the keys happen to run 0, 1, 2...
        // (a series with specials); some panels send one flat list of episodes. The season then comes from the episode itself.
        val seasons: List<Pair<String, List<JsonElement>>> = when (val all = root["episodes"]) {
            is JsonObject -> all.map { (key, value) -> key to value.asArray() }
            is JsonArray -> all.mapIndexed { index, value -> if (value is JsonObject && "id" in value) "" to listOf(value) else index.toString() to value.asArray() }
            else -> return emptyList()
        }
        val result = mutableListOf<Episode>()
        for ((seasonKey, episodes) in seasons) {
            for (entry in episodes) {
                val item = entry as? JsonObject ?: continue
                val info = item["info"] as? JsonObject
                val id = item.value("id", "episode_id")
                if (id.isBlank()) continue
                result += Episode(
                    id = id,
                    seriesId = seriesId,
                    season = seasonKey.toIntOrNull() ?: item.value("season").toIntOrNull() ?: 0,
                    number = item.value("episode_num", "episode").toIntOrNull() ?: 0,
                    title = item.value("title", "name").ifBlank { "Episode ${item.value("episode_num")}" },
                    extension = item.value("container_extension").ifBlank { "mp4" },
                    plot = info?.value("plot", "overview") ?: "",
                    image = info?.value("movie_image", "cover") ?: "",
                    airDate = info?.value("releasedate", "release_date", "air_date", "releaseDate").orEmpty().trim(),
                    duration = info?.let { i -> i.value("duration_secs").toLongOrNull()?.takeIf { it > 0 }?.let { "${it / 60} min" } ?: i.value("duration") }.orEmpty().trim(),
                    rating = info?.value("rating").orEmpty().trim().takeIf { it != "0" && it != "0.0" }.orEmpty(),
                )
            }
        }
        return result.sortedWith(compareBy(Episode::season, Episode::number))
    }

    /** The provider's archive URL for one programme: /timeshift/user/pass/<minutes>/<YYYY-MM-DD:HH-MM>/<id>.ts */
    fun timeshiftUrl(id: String, startText: String, minutes: Int): String {
        val user = URLEncoder.encode(credentials.username, "UTF-8").replace("+", "%20")
        val pass = URLEncoder.encode(credentials.password, "UTF-8").replace("+", "%20")
        return "${server.toString().trimEnd('/')}/timeshift/$user/$pass/$minutes/$startText/$id.ts"
    }

    /**
     * The provider's own start string for a programme (its server-local time), found in its archive listing by the
     * programme's unix start. This is what the archive URL needs, and it avoids guessing the provider's time zone.
     * Null when the listing is unavailable or does not have the programme.
     */
    suspend fun catchupStart(streamId: String, startMillis: Long): String? {
        val root = try { request("get_simple_data_table", mapOf("stream_id" to streamId)) as? JsonObject } catch (_: Exception) { null } ?: return null
        val wanted = (startMillis / 1000).toString()
        for (entry in root["epg_listings"]?.asArray() ?: emptyList()) {
            val item = entry as? JsonObject ?: continue
            if (item.value("start_timestamp") == wanted) return app.xtrmeplayer.data.Catchup.normaliseStart(item.value("start"))
        }
        return null
    }

    /** The provider's own time zone (from the login reply), which its archive times are written in. */
    suspend fun serverTimezone(): String = ((account()["server_info"] as? JsonObject)?.get("timezone") as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()

    fun liveUrl(id: String, hls: Boolean = false) = mediaUrl("live", id, if (hls) "m3u8" else "ts")
    fun movieUrl(id: String, extension: String) = mediaUrl("movie", id, extension.ifBlank { "mp4" })
    fun episodeUrl(id: String, extension: String) = mediaUrl("series", id, extension.ifBlank { "mp4" })

    fun xmlTvUrl(): HttpUrl = server.newBuilder()
        .addPathSegment("xmltv.php")
        .addQueryParameter("username", credentials.username)
        .addQueryParameter("password", credentials.password)
        .build()

    fun xmlTvRequest(): Request = Request.Builder().url(xmlTvUrl())
        .header("User-Agent", credentials.userAgent)
        .header("Accept", "*/*")
        .header("Accept-Encoding", "gzip")
        .header("Connection", "close")
        .build()

    private suspend fun categories(action: String): List<Category> = streamObjects(action) { index, item ->
        val id = item.value("category_id")
        if (id.isBlank()) null else Category(id, item.value("category_name", "name"), index, item.value("is_adult") == "1")
    }

    private fun channelFrom(index: Int, item: JsonObject): Channel? {
        val id = item.value("stream_id")
        return if (id.isBlank()) null else Channel(
            id = id,
            number = item.value("num", "stream_id").toIntOrNull() ?: 0,
            name = item.value("name", "title"),
            logo = item.value("stream_icon", "cover"),
            epgId = item.value("epg_channel_id").trim().lowercase(),
            categoryId = item.value("category_id"),
            position = index,
            archive = item.value("tv_archive") == "1",
            archiveDays = item.value("tv_archive_duration").toIntOrNull() ?: 0,
            adult = item.value("is_adult") == "1",
            categoryIds = (item["category_ids"] as? JsonArray)?.map { it.text() }?.filter { it.isNotBlank() } ?: emptyList(),
        )
    }

    private fun movieFrom(index: Int, item: JsonObject): MediaItem? {
        val id = item.value("stream_id")
        return if (id.isBlank()) null else MediaItem(
            id = id, name = item.value("name", "title"), image = item.value("stream_icon", "cover"),
            categoryId = item.value("category_id"), extension = item.value("container_extension").ifBlank { "mp4" },
            rating = item.value("rating"), position = index, adult = item.value("is_adult") == "1",
        )
    }

    private fun seriesFrom(index: Int, item: JsonObject): MediaItem? {
        val id = item.value("series_id")
        return if (id.isBlank()) null else MediaItem(
            id = id, name = item.value("name", "title"), image = item.value("cover", "stream_icon"),
            categoryId = item.value("category_id"), plot = item.value("plot"),
            rating = item.value("rating"), position = index, adult = item.value("is_adult") == "1",
        )
    }

    private suspend fun requestObject(action: String?, extra: Map<String, String> = emptyMap()): JsonObject {
        val element = request(action, extra)
        if (element !is JsonObject) throw XtreamException("Login failed — check server, username and password")
        if (action == null) {
            val user = element["user_info"] as? JsonObject
                ?: throw XtreamException("Login failed — invalid provider response")
            if (user.value("auth") == "0") throw XtreamException("Wrong username or password")
            val status = user.value("status")
            if (status.isNotEmpty() && !status.equals("Active", true)) {
                throw XtreamException("Account status: $status")
            }
        }
        return element
    }

    private suspend fun requestArray(action: String): List<JsonElement> = request(action).asArray()

    private fun apiRequest(action: String?, extra: Map<String, String> = emptyMap()): Request {
        val url = server.newBuilder().addPathSegment("player_api.php")
            .addQueryParameter("username", credentials.username)
            .addQueryParameter("password", credentials.password).apply {
                if (action != null) addQueryParameter("action", action)
                extra.forEach(::addQueryParameter)
            }.build()
        return Request.Builder().url(url)
            .header("User-Agent", credentials.userAgent)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "gzip")
            .header("Connection", "close")
            .build()
    }

    private fun checkStatus(response: Response) {
        if (response.code == 401 || response.code == 403) {
            throw XtreamException("Access denied (HTTP ${response.code}) — check login or User-Agent")
        }
        if (!response.isSuccessful) throw XtreamException("Server returned HTTP ${response.code}")
    }

    private suspend fun request(action: String?, extra: Map<String, String> = emptyMap()): JsonElement =
        withContext(Dispatchers.IO) {
            http.newCall(apiRequest(action, extra)).execute().use { response ->
                checkStatus(response)
                val bytes = response.body?.bytes() ?: throw XtreamException("Server sent an empty response")
                val text = decodeBody(bytes)
                if (text.isEmpty()) throw XtreamException("Server sent an empty response")
                try { json.parseToJsonElement(text) }
                catch (e: Exception) {
                    val hint = if (text.startsWith("<")) " (got a web page, not API data — check server URL/port)" else ""
                    throw XtreamException("Server sent an invalid response$hint", e)
                }
            }
        }

    /**
     * Reads a big list one item at a time. A provider with tens of thousands of titles answers with tens of megabytes of
     * JSON; building the whole tree for that ran a TV box out of memory, so each item is turned into a small object and
     * dropped. A provider that answers with an object keyed by id (not a plain array) falls back to reading it whole.
     */
    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun <T : Any> streamObjects(action: String, transform: (Int, JsonObject) -> T?): List<T> {
        val streamed: List<T>? = try {
            withContext(Dispatchers.IO) {
                http.newCall(apiRequest(action)).execute().use { response ->
                    checkStatus(response)
                    val body = response.body ?: throw XtreamException("Server sent an empty response")
                    val out = ArrayList<T>()
                    var index = 0
                    for (element in json.decodeToSequence(openJsonStream(body.byteStream()), JsonElement.serializer(), DecodeSequenceMode.ARRAY_WRAPPED)) {
                        if (element is JsonObject) transform(index, element)?.let(out::add)
                        index++
                    }
                    out
                }
            }
        } catch (e: SerializationException) { null } catch (e: IllegalArgumentException) { null }
        if (streamed != null) return streamed
        return requestArray(action).mapIndexedNotNull { index, element -> (element as? JsonObject)?.let { transform(index, it) } }
    }

    /** Undoes gzip that OkHttp left alone (we set Accept-Encoding ourselves) and skips a UTF-8 byte-order mark. */
    private fun openJsonStream(raw: InputStream): InputStream {
        val buffered = BufferedInputStream(raw, 64 * 1024)
        buffered.mark(4)
        val first = buffered.read()
        val second = buffered.read()
        buffered.reset()
        val stream = if (first == 0x1f && second == 0x8b) BufferedInputStream(GZIPInputStream(buffered), 64 * 1024) else buffered
        stream.mark(4)
        val bom = intArrayOf(stream.read(), stream.read(), stream.read())
        if (!(bom[0] == 0xEF && bom[1] == 0xBB && bom[2] == 0xBF)) stream.reset()
        return stream
    }

    private fun mediaUrl(kind: String, id: String, extension: String): String {
        // A playlist provider has no ids to build links from: each channel and movie carries its own.
        if (credentials.isPlaylist) return app.xtrmeplayer.data.PlayerDb.current()?.streamUrl(id).orEmpty()
        val user = URLEncoder.encode(credentials.username, "UTF-8").replace("+", "%20")
        val pass = URLEncoder.encode(credentials.password, "UTF-8").replace("+", "%20")
        return "${server.toString().trimEnd('/')}/$kind/$user/$pass/$id.$extension"
    }

    companion object {
        /** Mirrors the Kodi add-on: handle gzip that OkHttp did not undo (we set Accept-Encoding ourselves), BOM, whitespace. */
        internal fun decodeBody(raw: ByteArray): String {
            var data = raw
            if (data.size > 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()) {
                data = try { java.util.zip.GZIPInputStream(data.inputStream()).use { it.readBytes() } } catch (e: IOException) { data }
            }
            return String(data, Charsets.UTF_8).trimStart('\uFEFF').trim()
        }

        // One client for the whole app: a client is made for every channel change, and each used to bring its own threads and connections.
        private val sharedHttp by lazy {
            OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }

        fun defaultHttp(): OkHttpClient = sharedHttp

        fun normalizeServer(value: String): HttpUrl {
            var raw = value.trim()
            if (raw.isBlank()) throw XtreamException("Enter your provider server URL")
            if (!raw.contains("://")) raw = "http://$raw"
            raw = raw.substringBefore('?').substringBefore('#') // a whole pasted link: .../get.php?username=...&password=...
            for (suffix in listOf("/player_api.php", "/get.php", "/xmltv.php", "/panel_api.php")) {
                if (raw.endsWith(suffix, ignoreCase = true)) raw = raw.dropLast(suffix.length)
            }
            return try { raw.trimEnd('/').toHttpUrl() }
            catch (e: Exception) { throw XtreamException("Invalid server URL", e) }
        }
    }
}

fun JsonElement.asArray(): List<JsonElement> = when (this) {
    is JsonArray -> this
    is JsonObject -> this.values.toList()
    else -> emptyList()
}
