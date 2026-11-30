package app.xtrmeplayer.data

import android.content.Context

/** Name-based adult content detection, used to hide categories and channels by default. */
object AdultFilter {
    private val pattern = Regex(
        """(?i)(\bxxx\b|\badults?\b|\bporn\w*|\berotic\w*|\b18\s*\+|\bsex\b|\bplayboy\b|\bhustler\b|\bbrazzers\b|\bnsfw\b)""",
    )
    fun isAdult(name: String) = pattern.containsMatchIn(name)
}

class AppPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
    var hideAdult: Boolean
        get() = prefs.getBoolean("hide_adult", true)
        set(value) { prefs.edit().putBoolean("hide_adult", value).apply() }
}
