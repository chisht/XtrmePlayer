package app.xtrmeplayer.data

import android.content.Context
import android.content.Intent
import app.xtrmeplayer.ui.HubActivity
import app.xtrmeplayer.work.SyncWorker
import org.json.JSONArray
import org.json.JSONObject

/** One IPTV account the app can use. The first one keeps the original database file, so nothing is lost when more are added. */
data class Provider(val id: String, val name: String, val credentials: Credentials) {
    val dbFile get() = ProviderState.dbFile(id)
}

/**
 * Which provider is active, kept in plain preferences (it is not secret) so that the database and the per-provider
 * settings can be chosen cheaply, many times a second, without opening the encrypted store.
 */
object ProviderState {
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("provider_state", Context.MODE_PRIVATE)

    /** "1" until a second provider exists: the single-provider app used one database and one set of settings. */
    fun activeId(context: Context): String = prefs(context).getString("active", "1") ?: "1"
    fun setActive(context: Context, id: String) { prefs(context).edit().putString("active", id).apply() }

    fun dbFile(id: String) = if (id == "1") "player.db" else "player_$id.db"
    fun dbFile(context: Context) = dbFile(activeId(context))

    /** Settings that belong to one provider (last channel, hidden groups, ...) are stored under a key that names it. */
    fun scoped(context: Context, key: String): String = activeId(context).let { if (it == "1") key else "$key@$it" }
}

/** Switching restarts the app on the other provider's data. */
object ProviderSwitch {
    private const val STALE_MS = 12 * 3_600_000L

    /** [chosenAtStart]: the switch was made from the "which provider?" question at app start, so carry on to the start screen. */
    fun activate(context: Context, id: String, chosenAtStart: Boolean = false) {
        val app = context.applicationContext
        CredentialStore(app).setActive(id)
        // A provider that has not been updated for a while refreshes as soon as it is switched to.
        val last = try { PlayerDb.get(app).lastSync() } catch (_: Exception) { 0L }
        if (System.currentTimeMillis() - last > STALE_MS) SyncWorker.refreshNow(app)
        context.startActivity(Intent(context, HubActivity::class.java)
            .putExtra(HubActivity.EXTRA_FIRST_START, chosenAtStart).putExtra(HubActivity.EXTRA_PROVIDER_CHOSEN, chosenAtStart)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }
}

internal fun Provider.toJson() = JSONObject()
    .put("id", id).put("name", name).put("server", credentials.server).put("username", credentials.username)
    .put("password", credentials.password).put("ua", credentials.userAgent).put("type", credentials.type).put("epg", credentials.epgUrl)

internal fun providerFromJson(o: JSONObject) = Provider(
    o.getString("id"), o.optString("name", "Provider"),
    Credentials(o.optString("server"), o.optString("username"), o.optString("password"),
        o.optString("ua").ifBlank { Credentials.DEFAULT_USER_AGENT },
        o.optString("type").ifBlank { Credentials.TYPE_XTREAM }, o.optString("epg")),
)

internal fun parseProviders(json: String): List<Provider> = try {
    val array = JSONArray(json)
    (0 until array.length()).map { providerFromJson(array.getJSONObject(it)) }
} catch (_: Exception) { emptyList() }

internal fun providersJson(list: List<Provider>) = JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }.toString()
