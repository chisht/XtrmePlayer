package app.xtrmeplayer.ui

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.Catchup
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.Programme
import app.xtrmeplayer.net.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.TimeZone

/**
 * Opens the provider's archive stream for one programme in the full-screen player (with its seek bar).
 * [release] frees the screen's own stream first, so the connection goes to the player.
 */
fun AppCompatActivity.playCatchup(channel: Channel, programme: Programme, release: () -> Unit) {
    lifecycleScope.launch {
        val url = catchupUrl(channel, programme)
        release()
        startActivity(PlayerActivity.episodeIntent(this@playCatchup, url, "${channel.name}  ·  ${programme.title}"))
    }
}

/** The provider's archive address for one programme. */
suspend fun AppCompatActivity.catchupUrl(channel: Channel, programme: Programme): String {
    val credentials = CredentialStore(this).load()
    val prefs = AppPrefs(this)
    val client = XtreamClient(credentials)
    // Best: the provider's own listing says what its clock read at the start. Otherwise work it out from its time zone.
    val startText = withContext(Dispatchers.IO) {
        client.catchupStart(channel.id, programme.start) ?: run {
            var id = prefs.serverTimezone
            if (id.isBlank()) {
                id = try { client.serverTimezone() } catch (_: Exception) { "" }
                if (id.isNotBlank()) prefs.serverTimezone = id
            }
            Catchup.startString(programme.start, TimeZone.getTimeZone(id.ifBlank { "UTC" }))
        }
    }
    return client.timeshiftUrl(channel.id, startText, Catchup.minutes(programme, Catchup.PAD_MINUTES))
}
