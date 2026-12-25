package app.xtrmeplayer.data

import android.content.Context
import android.os.SystemClock
import java.security.MessageDigest
import java.security.SecureRandom

/** A PIN that is asked for before adult content or hidden groups can be shown. Only a salted hash is stored. */
class ParentalPin(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
    val isSet: Boolean get() = !prefs.getString(KEY, "").isNullOrBlank()

    fun set(pin: String) {
        require(isValid(pin))
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }.hex()
        prefs.edit().putString(KEY, "$salt:${hash(salt, pin)}").apply()
    }
    fun clear() { prefs.edit().remove(KEY).apply() }

    /** Whether [pin] is right. After five wrong ones nothing is accepted for a minute. */
    fun check(pin: String, now: Long = SystemClock.elapsedRealtime()): Boolean {
        if (lockedFor(now) > 0) return false
        val (salt, expected) = prefs.getString(KEY, "").orEmpty().split(':').takeIf { it.size == 2 } ?: return true
        if (hash(salt, pin) == expected) { wrong = 0; return true }
        if (++wrong >= 5) { wrong = 0; lockedUntil = now + 60_000 }
        return false
    }

    /** Milliseconds until another try is allowed. */
    fun lockedFor(now: Long = SystemClock.elapsedRealtime()): Long = (lockedUntil - now).coerceAtLeast(0)

    private fun hash(salt: String, pin: String) = MessageDigest.getInstance("SHA-256").digest("$salt:$pin".toByteArray()).hex()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    companion object {
        const val KEY = "parental_pin"
        private var wrong = 0
        private var lockedUntil = 0L
        fun isValid(pin: String) = pin.length in 4..8 && pin.all { it in '0'..'9' }
    }
}
