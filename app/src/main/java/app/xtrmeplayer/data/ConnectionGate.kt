package app.xtrmeplayer.data

import android.content.Context
import app.xtrmeplayer.net.XtreamClient
import kotlinx.serialization.json.JsonObject

/**
 * "Adapt to connection limit". When it is on and the connection test passed for this server and login, a preview
 * stream is only opened if the account has a free connection, so it never kicks the viewer's other device or player.
 */
object ConnectionGate {
    fun key(credentials: Credentials) = "${credentials.server.trim().trimEnd('/')}|${credentials.username}"

    fun enabled(context: Context, credentials: Credentials): Boolean {
        val prefs = AppPrefs(context)
        return prefs.adaptToLimit && prefs.connTestKey == key(credentials)
    }

    /**
     * A message when every connection is already in use by something else, or null when it is fine to open a stream
     * (or when the setting is off or the count is unknown). [ownOpen]: our own preview stream is already counted.
     */
    suspend fun blocked(context: Context, ownOpen: Boolean): String? {
        val credentials = try { CredentialStore(context).load() } catch (_: Exception) { return null }
        if (!credentials.configured || !enabled(context, credentials)) return null
        return try {
            val user = XtreamClient(credentials).account()["user_info"] as? JsonObject ?: return null
            val active = user.value("active_cons").toIntOrNull() ?: return null
            val max = user.value("max_connections").toIntOrNull() ?: return null
            val others = active - (if (ownOpen) 1 else 0)
            if (others >= max) "All $max of your connections are in use elsewhere. Stop another player to preview channels." else null
        } catch (_: Exception) { null }
    }
}
