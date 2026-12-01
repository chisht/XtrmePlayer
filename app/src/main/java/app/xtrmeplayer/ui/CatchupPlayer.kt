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
        val credentials = CredentialStore(this@playCatchup).load()
        val prefs = AppPrefs(this@playCatchup)
        val zone = withContext(Dispatchers.IO) {
            var id = prefs.serverTimezone
            if (id.isBlank()) {
                id = try { XtreamClient(credentials).serverTimezone() } catch (_: Exception) { "" }
                if (id.isNotBlank()) prefs.serverTimezone = id
            }
            TimeZone.getTimeZone(id.ifBlank { "UTC" })
        }
        val url = XtreamClient(credentials).timeshiftUrl(channel.id, programme.start, Catchup.minutes(programme), zone)
        release()
        startActivity(PlayerActivity.episodeIntent(this@playCatchup, url, "${channel.name}  ·  ${programme.title}"))
    }
}
