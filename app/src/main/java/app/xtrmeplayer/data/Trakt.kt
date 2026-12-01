package app.xtrmeplayer.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** The user's own Trakt app (Client ID and Secret, typed in Settings) and the tokens from linking their account. */
data class TraktAccount(
    val clientId: String = "",
    val clientSecret: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val createdAt: Long = 0,
    val expiresIn: Long = 0,
    val username: String = "",
) {
    val configured get() = clientId.isNotBlank() && clientSecret.isNotBlank()
    val linked get() = configured && accessToken.isNotBlank()
}

interface TraktTokens {
    fun load(): TraktAccount
    fun save(account: TraktAccount)
}

/** Keeps the Trakt secret and tokens encrypted, like the provider password. */
class TraktStore(context: Context) : TraktTokens {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        try {
            val key = MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(
                appContext, "trakt", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (_: Exception) {
            appContext.getSharedPreferences("trakt_fallback", Context.MODE_PRIVATE)
        }
    }

    override fun load() = TraktAccount(
        prefs.getString("client_id", "")!!, prefs.getString("client_secret", "")!!,
        prefs.getString("access_token", "")!!, prefs.getString("refresh_token", "")!!,
        prefs.getLong("created_at", 0), prefs.getLong("expires_in", 0), prefs.getString("username", "")!!,
    )

    override fun save(account: TraktAccount) {
        prefs.edit().putString("client_id", account.clientId).putString("client_secret", account.clientSecret)
            .putString("access_token", account.accessToken).putString("refresh_token", account.refreshToken)
            .putLong("created_at", account.createdAt).putLong("expires_in", account.expiresIn)
            .putString("username", account.username).apply()
    }
}

class TraktException(message: String, val code: Int = 0) : Exception(message)

data class DeviceCode(val deviceCode: String, val userCode: String, val url: String, val expiresIn: Int, val interval: Int)

sealed class TraktPoll {
    object Linked : TraktPoll()
    object Pending : TraktPoll()
    object SlowDown : TraktPoll()
    class Failed(val message: String) : TraktPoll()
}

/** What is playing, as Trakt wants to hear about it: a movie by title and year, or an episode by show, season and number. */
data class MediaRef(val movie: Boolean, val title: String, val year: Int? = null, val season: Int = 0, val episode: Int = 0) {
    fun body(progress: Double): JsonObject = buildJsonObject {
        if (movie) put("movie", buildJsonObject { put("title", title); year?.let { put("year", it) } })
        else {
            put("show", buildJsonObject { put("title", title) })
            put("episode", buildJsonObject { put("season", season); put("number", episode) })
        }
        put("progress", Math.round(progress.coerceIn(0.0, 100.0) * 100) / 100.0)
    }
}

data class WatchedMovie(val title: String, val year: Int?)
data class WatchedShow(val title: String, val year: Int?, val episodes: Set<String>)

/** Talks to Trakt. [base] is only different in tests. */
class TraktClient(
    private val tokens: TraktTokens,
    private val http: OkHttpClient = OkHttpClient(),
    private val base: String = "https://api.trakt.tv",
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private class Reply(val code: Int, val body: JsonElement?)

    private suspend fun call(method: String, path: String, body: JsonObject? = null, access: String? = null): Reply = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url((base.trimEnd('/') + path).toHttpUrl())
            .header("trakt-api-version", "2").header("trakt-api-key", tokens.load().clientId).header("User-Agent", "XtrmePlayer")
        if (access != null) builder.header("Authorization", "Bearer $access")
        val payload = (body?.toString() ?: "").toRequestBody("application/json".toMediaType())
        builder.method(method, if (method == "GET") null else payload)
        try {
            http.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                Reply(response.code, if (text.isBlank()) null else try { Json.parseToJsonElement(text) } catch (_: Exception) { null })
            }
        } catch (e: IOException) { throw TraktException("Cannot reach Trakt: ${e.message}") }
    }

    // ------------------------------------------------------------------ linking

    /** Step 1 of linking: a short code to type at trakt.tv/activate. Null when Trakt does not accept the Client ID. */
    suspend fun deviceCode(): DeviceCode? {
        val reply = call("POST", "/oauth/device/code", buildJsonObject { put("client_id", tokens.load().clientId) })
        val d = reply.body as? JsonObject ?: return null
        if (reply.code != 200) return null
        return DeviceCode(
            d.text("device_code"), d.text("user_code"), d.text("verification_url").ifBlank { "https://trakt.tv/activate" },
            d["expires_in"]?.jsonPrimitive?.intOrNull ?: 600, d["interval"]?.jsonPrimitive?.intOrNull ?: 5,
        )
    }

    /** Step 2: ask whether the code has been entered yet. */
    suspend fun pollToken(code: DeviceCode): TraktPoll {
        val account = tokens.load()
        val reply = call("POST", "/oauth/device/token", buildJsonObject {
            put("code", code.deviceCode); put("client_id", account.clientId); put("client_secret", account.clientSecret)
        })
        return when (reply.code) {
            200 -> {
                saveTokens(reply.body as? JsonObject ?: return TraktPoll.Failed("Trakt sent no token"))
                try { tokens.save(tokens.load().copy(username = username())) } catch (_: TraktException) { }
                TraktPoll.Linked
            }
            400 -> TraktPoll.Pending
            429 -> TraktPoll.SlowDown
            404 -> TraktPoll.Failed("Invalid code.")
            409 -> TraktPoll.Failed("That code was already used.")
            410 -> TraktPoll.Failed("The code expired. Try again.")
            418 -> TraktPoll.Failed("Access was denied on Trakt.")
            else -> TraktPoll.Failed("Trakt answered HTTP ${reply.code}.")
        }
    }

    private fun saveTokens(data: JsonObject) {
        val old = tokens.load()
        tokens.save(old.copy(
            accessToken = data.text("access_token"), refreshToken = data.text("refresh_token").ifBlank { old.refreshToken },
            createdAt = data["created_at"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: now(),
            expiresIn = data["expires_in"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 7_776_000,
        ))
    }

    suspend fun username(): String =
        (((api("GET", "/users/settings") as? JsonObject)?.get("user") as? JsonObject)?.get("username") as? JsonPrimitive)?.contentOrNull.orEmpty()

    suspend fun unlink() {
        val account = tokens.load()
        if (account.accessToken.isNotBlank()) {
            try {
                call("POST", "/oauth/revoke", buildJsonObject {
                    put("token", account.accessToken); put("client_id", account.clientId); put("client_secret", account.clientSecret)
                })
            } catch (_: TraktException) { }
        }
        tokens.save(account.copy(accessToken = "", refreshToken = "", createdAt = 0, expiresIn = 0, username = ""))
    }

    // ------------------------------------------------------------------ calls

    private suspend fun refresh() {
        val account = tokens.load()
        val reply = call("POST", "/oauth/token", buildJsonObject {
            put("refresh_token", account.refreshToken); put("client_id", account.clientId); put("client_secret", account.clientSecret)
            put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob"); put("grant_type", "refresh_token")
        })
        val data = reply.body as? JsonObject
        if (reply.code == 200 && data != null && data.text("access_token").isNotBlank()) { saveTokens(data); return }
        if (reply.code == 400 || reply.code == 401) {
            tokens.save(account.copy(accessToken = "", refreshToken = ""))
            throw TraktException("The Trakt link expired. Link your account again in Settings.", reply.code)
        }
        throw TraktException("Trakt token refresh failed (HTTP ${reply.code})", reply.code)
    }

    suspend fun api(method: String, path: String, body: JsonObject? = null): JsonElement? {
        var account = tokens.load()
        if (account.accessToken.isBlank()) throw TraktException("Trakt account not linked")
        if (now() > account.createdAt + account.expiresIn - 3600) { refresh(); account = tokens.load() }
        var reply = call(method, path, body, account.accessToken)
        if (reply.code == 401) { refresh(); reply = call(method, path, body, tokens.load().accessToken) }
        if (reply.code == 429) throw TraktException("Trakt is rate limiting. Try again shortly.", 429)
        if (reply.code >= 400) throw TraktException("Trakt error (HTTP ${reply.code})", reply.code)
        return reply.body
    }

    suspend fun watchedMovies(): List<WatchedMovie> = (api("GET", "/sync/watched/movies") as? JsonArray ?: JsonArray(emptyList())).mapNotNull {
        val movie = it.jsonObject["movie"] as? JsonObject ?: return@mapNotNull null
        WatchedMovie(movie.text("title"), movie["year"]?.jsonPrimitive?.intOrNull)
    }

    suspend fun watchedShows(): List<WatchedShow> = (api("GET", "/sync/watched/shows") as? JsonArray ?: JsonArray(emptyList())).mapNotNull {
        val entry = it.jsonObject
        val show = entry["show"] as? JsonObject ?: return@mapNotNull null
        val episodes = buildSet {
            for (season in entry["seasons"]?.jsonArray ?: JsonArray(emptyList())) {
                val number = season.jsonObject["number"]?.jsonPrimitive?.intOrNull ?: continue
                if (number <= 0) continue
                for (episode in season.jsonObject["episodes"]?.jsonArray ?: JsonArray(emptyList())) {
                    episode.jsonObject["number"]?.jsonPrimitive?.intOrNull?.let { add("$number:$it") }
                }
            }
        }
        WatchedShow(show.text("title"), show["year"]?.jsonPrimitive?.intOrNull, episodes)
    }

    /** [action] is start, pause or stop. A stop past about 80% makes Trakt record the watch. A repeat (409) is ignored. */
    suspend fun scrobble(action: String, ref: MediaRef, progress: Double) {
        try { api("POST", "/scrobble/$action", ref.body(progress)) } catch (e: TraktException) { if (e.code != 409) throw e }
    }

    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
}
