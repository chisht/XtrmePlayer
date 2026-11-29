package app.xtrmeplayer.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

data class Credentials(
    val server: String = "",
    val username: String = "",
    val password: String = "",
    val userAgent: String = DEFAULT_USER_AGENT,
) {
    val configured get() = server.isNotBlank() && username.isNotBlank()

    companion object {
        const val DEFAULT_USER_AGENT = "TiviMate/5.3.3 (Android 12)"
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

    fun load() = Credentials(
        server = encrypted.getString("server", "") ?: "",
        username = encrypted.getString("username", "") ?: "",
        password = encrypted.getString("password", "") ?: "",
        userAgent = encrypted.getString("user_agent", Credentials.DEFAULT_USER_AGENT)
            ?.ifBlank { Credentials.DEFAULT_USER_AGENT } ?: Credentials.DEFAULT_USER_AGENT,
    )

    fun save(credentials: Credentials) {
        encrypted.edit()
            .putString("server", credentials.server.trim())
            .putString("username", credentials.username.trim())
            .putString("password", credentials.password)
            .putString("user_agent", credentials.userAgent.ifBlank { Credentials.DEFAULT_USER_AGENT })
            .apply()
    }

    fun clear() {
        encrypted.edit().clear().apply()
    }
}
