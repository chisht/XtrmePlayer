package app.xtrmeplayer.data

import android.content.Context

/**
 * Adult-content detection, ported from the Kodi add-on so both behave the same:
 * the provider's own `is_adult` flag, group names, and only unambiguous item names
 * ("Adult Swim" is a cartoon channel and "Sexy Beast" is a film, so neither is hidden).
 */
object AdultFilter {
    private val group = Regex(
        """\bxxx|\bporn|\badults?\b(?!\s*swim)|\b18\s*\+|\+\s*18\b|\berotic|\bsexy?\b""" +
            """|\bplayboy|\bhustler|\bbrazzers|\bhentai|\bonlyfans""",
        RegexOption.IGNORE_CASE,
    )
    private val name = Regex("""\bxxx\b|\bporn|\b18\s*\+|\+\s*18\b|\bhentai""", RegexOption.IGNORE_CASE)

    fun isAdultGroup(value: String) = group.containsMatchIn(value)
    fun isAdultName(value: String) = name.containsMatchIn(value)

    fun categories(list: List<Category>) = list.map { it.copy(adult = it.adult || isAdultGroup(it.name)) }

    private fun adultIds(categories: List<Category>) = categories.filter { it.adult }.map { it.id }.toSet()

    fun channels(list: List<Channel>, categories: List<Category>): List<Channel> {
        val adult = adultIds(categories)
        return list.map { c ->
            c.copy(adult = c.adult || c.categoryId in adult || c.categoryIds.any { it in adult } || isAdultName(c.name))
        }
    }

    fun media(list: List<MediaItem>, categories: List<Category>): List<MediaItem> {
        val adult = adultIds(categories)
        return list.map { m -> m.copy(adult = m.adult || m.categoryId in adult || isAdultName(m.name)) }
    }
}

class AppPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
    var hideAdult: Boolean
        get() = prefs.getBoolean("hide_adult", true)
        set(value) { prefs.edit().putBoolean("hide_adult", value).apply() }

    /** Tune the highlighted channel in the mini player after a pause. Off by default: every channel you rest on opens a stream. */
    var previewOnFocus: Boolean
        get() = prefs.getBoolean("preview_on_focus", false)
        set(value) { prefs.edit().putBoolean("preview_on_focus", value).apply() }

    /** "Adapt to connection limit": only honoured once the connection test passed for the current server and login. */
    var adaptToLimit: Boolean
        get() = prefs.getBoolean("adapt_to_limit", false)
        set(value) { prefs.edit().putBoolean("adapt_to_limit", value).apply() }

    /** server|user the connection test passed for ("" when it has not). */
    var connTestKey: String
        get() = prefs.getString("conn_test_key", "")!!
        set(value) { prefs.edit().putString("conn_test_key", value).apply() }

    /** Group ids repeat between live, movies and series, so a hidden group is stored as "kind:id". */
    fun groupKey(kind: String, id: String) = "$kind:$id"

    /** Channels and groups hidden from the context menu. Undone from Settings. */
    var hiddenChannels: Set<String>
        get() = prefs.getStringSet("hidden_channels", emptySet())!!.toSet()
        set(value) { prefs.edit().putStringSet("hidden_channels", value).apply() }
    var hiddenGroups: Set<String>
        get() = prefs.getStringSet("hidden_groups", emptySet())!!.toSet()
        set(value) { prefs.edit().putStringSet("hidden_groups", value).apply() }

    /** Earlier searches, newest first, kept separately for each kind of search ("all" and "guide"). */
    fun searches(kind: String): List<String> = prefs.getString("search_$kind", "")!!.split('\n').filter { it.isNotBlank() }

    fun addSearch(kind: String, term: String) {
        val clean = term.trim().replace('\n', ' ')
        if (clean.isEmpty()) return
        val updated = (listOf(clean) + searches(kind).filterNot { it.equals(clean, ignoreCase = true) }).take(15)
        prefs.edit().putString("search_$kind", updated.joinToString("\n")).apply()
    }

    fun removeSearch(kind: String, term: String) {
        prefs.edit().putString("search_$kind", searches(kind).filterNot { it == term }.joinToString("\n")).apply()
    }

    fun clearSearches(kind: String) { prefs.edit().remove("search_$kind").apply() }
}
