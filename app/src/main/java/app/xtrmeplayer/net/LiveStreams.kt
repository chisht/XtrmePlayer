package app.xtrmeplayer.net

import app.xtrmeplayer.data.AppPrefs
import java.util.concurrent.ConcurrentHashMap

/**
 * Which address a live channel is opened with. MPEG-TS starts fastest and is tried first; some channels only work as HLS,
 * so one that keeps failing is switched over and remembered until the app closes. Settings can fix either format.
 */
object LiveStreams {
    private val hls = ConcurrentHashMap.newKeySet<String>()
    private fun key(client: XtreamClient, id: String) = "${client.server}|${client.credentials.username}|$id"

    fun url(prefs: AppPrefs, client: XtreamClient, id: String): String =
        if (client.credentials.isPlaylist) client.liveUrl(id) // a playlist has one address for each channel
        else client.liveUrl(id, hls = when (prefs.liveFormat) { "hls" -> true; "ts" -> false; else -> key(client, id) in hls })

    /** The channel failed twice in a row: try the other format. */
    fun tryOther(client: XtreamClient, id: String) { key(client, id).let { if (!hls.add(it)) hls.remove(it) } }

    /** Neither format worked: start with MPEG-TS again next time. */
    fun forget(client: XtreamClient, id: String) { hls.remove(key(client, id)) }
}
