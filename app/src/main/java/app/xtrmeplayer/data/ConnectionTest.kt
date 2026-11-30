package app.xtrmeplayer.data

import app.xtrmeplayer.net.XtreamClient
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.Request

data class ConnectionResult(val passed: Boolean, val text: String)

/**
 * "Does this provider's connection count move?" Opens one live stream, watches active_cons rise, closes it and
 * watches it fall. Same test as the Kodi add-on's "Test connection reporting".
 */
class ConnectionTest(private val client: XtreamClient) {
    private data class Counts(val active: Int?, val max: Int?)

    private suspend fun counts(): Counts {
        val user = client.account()["user_info"] as? JsonObject
        return Counts(user?.value("active_cons")?.toIntOrNull(), user?.value("max_connections")?.toIntOrNull())
    }

    private suspend fun poll(wait: Long, step: Long, ok: (Int) -> Boolean): Pair<Int?, Long?> {
        val start = System.currentTimeMillis()
        var last: Int? = null
        while (System.currentTimeMillis() - start < wait) {
            last = counts().active
            if (last != null && ok(last)) return last to (System.currentTimeMillis() - start)
            delay(step)
        }
        return last to null
    }

    suspend fun run(
        channelId: String, onStatus: (String) -> Unit,
        riseWaitMs: Long = 25_000, fallWaitMs: Long = 60_000, stepMs: Long = 2_000,
    ): ConnectionResult {
        val before = try { counts() } catch (e: Exception) { return ConnectionResult(false, "Could not read the account: ${e.message}") }
        val base = before.active ?: return ConnectionResult(false,
            "Your provider does not report a connection count (active_cons), so it cannot be used.")
        val limit = before.max?.let { " of $it" } ?: ""
        onStatus("Opening a stream (connections now: $base$limit)…")
        var rose: Int? = null; var riseMs: Long? = null
        var fell: Int? = null; var fallMs: Long? = null
        coroutineScope {
            val holder = launch(Dispatchers.IO) { hold(channelId) }
            try {
                onStatus("Waiting for the provider to count it (started at $base)…")
                val (r, t) = poll(riseWaitMs, stepMs) { it >= base + 1 }
                rose = r; riseMs = t
            } finally { holder.cancel() }
            holder.join()
            if (riseMs != null) {
                onStatus("Stream closed. Waiting for the count to drop…")
                val (f, t) = poll(fallWaitMs, stepMs) { it <= base }
                fell = f; fallMs = t
            }
        }
        return when {
            riseMs == null -> ConnectionResult(false, "The count did not go up while a stream was open (stayed at $rose, started at $base). This provider does not report it live.")
            fallMs == null -> ConnectionResult(false, "The count went up ($base → $rose) but did not come back down within ${fallWaitMs / 1000} seconds (now $fell). It lags too much to rely on.")
            else -> ConnectionResult(true, "The count went $base → $rose in ${riseMs!! / 1000} s, and back to $fell ${fallMs!! / 1000} s after the stream closed.")
        }
    }

    /** Hold a live stream open, reading it, until cancelled. */
    private suspend fun hold(channelId: String) {
        val request = Request.Builder().url(client.liveUrl(channelId)).header("User-Agent", client.credentials.userAgent).build()
        val call = client.httpClient.newCall(request)
        // A blocked read does not notice coroutine cancellation, so closing the stream has to cancel the call itself.
        currentCoroutineContext()[kotlinx.coroutines.Job]?.invokeOnCompletion { call.cancel() }
        try {
            call.execute().use { response ->
                val source = response.body?.source() ?: return
                val buffer = ByteArray(16 * 1024)
                val stream = source.inputStream()
                while (currentCoroutineContext().isActive && stream.read(buffer) >= 0) { /* keep it open */ }
            }
        } catch (_: CancellationException) {
        } catch (_: Exception) {
        } finally { call.cancel() }
    }
}
