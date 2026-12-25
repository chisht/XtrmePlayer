package app.xtrmeplayer.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

data class Credentials(
    val server: String = "",
    val username: String = "",
    val password: String = "",
    /** Blank means automatic: the app names itself, e.g. "XtrmePlayer/0.3.17 (Android 14)" (see [UserAgent]). */
    val userAgent: String = "",
    /** "xtream" (server, username, password) or "m3u" (server is the playlist link; [epgUrl] is an optional XMLTV guide link). */
    val type: String = TYPE_XTREAM,
    val epgUrl: String = "",
) {
    val isPlaylist get() = type == TYPE_M3U
    val configured get() = server.isNotBlank() && (isPlaylist || username.isNotBlank())

    companion object {
        /** What earlier versions sent by default (it posed as another player). Treated as automatic and replaced. */
        const val LEGACY_USER_AGENT = "TiviMate/5.3.3 (Android 12)"
        const val TYPE_XTREAM = "xtream"
        const val TYPE_M3U = "m3u"
    }
}

class CredentialStore(context: Context) {
    private val appContext = context.applicationContext
    private val plain by lazy {
        appContext.getSharedPreferences("account_fallback", Context.MODE_PRIVATE)
    }
    private val encrypted by lazy {
        try {
            val key = MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(
                appContext, "account", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (_: Exception) {
            // Older TV boxes can have a broken keystore after a firmware update.
            // Keep setup usable; these preferences are private to the app.
            plain
        }
    }

    // ---- providers: a list kept in the encrypted store, one of them active. Older installs hold a single login in
    // plain keys; it becomes "Provider 1" (which keeps the original database file) the first time the list is read.
    fun all(): List<Provider> = readAll().map { p ->
        // An automatic User-Agent is worked out now, so it always names the version and Android release that are running.
        p.copy(credentials = p.credentials.copy(userAgent = UserAgent.resolve(appContext, p.credentials.userAgent)))
    }

    private fun readAll(): List<Provider> {
        val stored = encrypted.getString("providers", null)
        if (stored != null) return parseProviders(stored)
        val legacy = Credentials(
            encrypted.getString("server", "") ?: "", encrypted.getString("username", "") ?: "",
            encrypted.getString("password", "") ?: "",
            encrypted.getString("user_agent", "") ?: "",
        )
        if (!legacy.configured) return emptyList()
        val list = listOf(Provider("1", "Provider 1", legacy))
        write(list, nextId = 2)
        ProviderState.setActive(appContext, "1")
        encrypted.edit().remove("server").remove("username").remove("password").remove("user_agent").apply()
        return list
    }

    private fun write(list: List<Provider>, nextId: Int = nextId()) {
        encrypted.edit().putString("providers", providersJson(list)).putInt("next_id", nextId).apply()
    }

    private fun nextId() = encrypted.getInt("next_id", 1)

    fun active(): Provider? = all().let { list -> list.firstOrNull { it.id == ProviderState.activeId(appContext) } ?: list.firstOrNull() }

    fun load() = active()?.credentials ?: Credentials()

    /** Saves the login of the active provider (creating the first provider when there is none yet). */
    fun save(credentials: Credentials) {
        val clean = credentials.copy(server = credentials.server.trim(), username = credentials.username.trim(),
            userAgent = credentials.userAgent)
        val list = all()
        val current = active()
        if (current == null) {
            val id = nextId().toString()
            write(list + Provider(id, "Provider $id", clean), nextId = id.toInt() + 1)
            ProviderState.setActive(appContext, id)
        } else write(list.map { if (it.id == current.id) it.copy(credentials = clean) else it })
    }

    /** Adds a provider without switching to it. */
    fun add(name: String, credentials: Credentials): Provider {
        val id = nextId().toString()
        val provider = Provider(id, name.trim().ifBlank { "Provider $id" }, credentials.copy(
            server = credentials.server.trim(), username = credentials.username.trim(),
            userAgent = credentials.userAgent))
        write(all() + provider, nextId = id.toInt() + 1)
        return provider
    }

    fun setActive(id: String) = ProviderState.setActive(appContext, id)

    fun rename(id: String, name: String) {
        if (name.isBlank()) return
        write(all().map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    /** Removes a provider and its saved channels. Returns the providers that remain. */
    fun remove(id: String): List<Provider> {
        val removed = all().firstOrNull { it.id == id }
        val rest = all().filterNot { it.id == id }
        write(rest)
        removed?.let { PlayerDb.delete(appContext, it.dbFile) }
        if (ProviderState.activeId(appContext) == id) rest.firstOrNull()?.let { ProviderState.setActive(appContext, it.id) }
        return rest
    }

    /** Signs out of the active provider. */
    fun clear() { active()?.let { remove(it.id) } }
}

/** The User-Agent the app sends. Some providers refuse Kodi's, so by default the app names itself, honestly. */
object UserAgent {
    fun default(context: Context): String {
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName?.substringBefore(' ')
        } catch (_: Exception) { null }
        return "XtrmePlayer/${version?.takeIf { it.isNotBlank() } ?: "0"} (Android ${android.os.Build.VERSION.RELEASE})"
    }

    /** Blank, what older versions sent by default, or an earlier automatic value: all replaced by the current one. */
    fun isAutomatic(userAgent: String) =
        userAgent.isBlank() || userAgent == Credentials.LEGACY_USER_AGENT || userAgent.startsWith("XtrmePlayer/")

    fun resolve(context: Context, userAgent: String) = if (isAutomatic(userAgent)) default(context) else userAgent
}
