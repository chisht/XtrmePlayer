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
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
    /** Settings that belong to one provider (last channel, hidden groups, ...) are kept apart for each. */
    private fun s(key: String) = ProviderState.scoped(appContext, key)
    var hideAdult: Boolean
        get() = prefs.getBoolean("hide_adult", true)
        set(value) { prefs.edit().putBoolean("hide_adult", value).apply() }

    /** Tune the highlighted channel in the mini player after a pause. Off by default: every channel you rest on opens a stream. */
    var previewOnFocus: Boolean
        get() = prefs.getBoolean("preview_on_focus", false)
        set(value) { prefs.edit().putBoolean("preview_on_focus", value).apply() }

    /** How long the cursor rests on a channel before it starts playing in the mini player (when previewing is on). */
    var previewDelaySeconds: Int
        get() = prefs.getInt("preview_delay_seconds", 2).coerceIn(1, 15)
        set(value) { prefs.edit().putInt("preview_delay_seconds", value.coerceIn(1, 15)).apply() }

    /** "Adapt to connection limit": only honoured once the connection test passed for the current server and login. */
    var adaptToLimit: Boolean
        get() = prefs.getBoolean("adapt_to_limit", false)
        set(value) { prefs.edit().putBoolean("adapt_to_limit", value).apply() }

    /** server|user the connection test passed for ("" when it has not). */
    var connTestKey: String
        get() = prefs.getString("conn_test_key", "")!!
        set(value) { prefs.edit().putString("conn_test_key", value).apply() }

    /** The last two non-adult channels watched, for "start on the last channel" and 0 = recall. */
    var lastChannelId: String
        get() = prefs.getString(s("last_channel"), "")!!
        private set(value) { prefs.edit().putString(s("last_channel"), value).apply() }
    var previousChannelId: String
        get() = prefs.getString(s("previous_channel"), "")!!
        private set(value) { prefs.edit().putString(s("previous_channel"), value).apply() }

    /** Adult channels are never remembered, so they cannot become the startup channel or the recall target. */
    fun noteChannel(channel: Channel) {
        if (channel.adult) return
        recentChannels = (listOf(channel.id) + recentChannels.filterNot { it == channel.id }).take(15)
        if (channel.id == lastChannelId) return
        previousChannelId = lastChannelId
        lastChannelId = channel.id
    }

    /** How the picture fills the screen in full screen: "fit" (all of it), "zoom" (fill, crop the edges) or "stretch". */
    var pictureMode: String
        get() = prefs.getString("picture_mode", "fit")!!
        set(value) { prefs.edit().putString("picture_mode", value).apply() }

    /** Ask the TV to switch to the video's frame rate when it can do so without blanking the screen. */
    var matchFrameRate: Boolean
        get() = prefs.getBoolean("match_frame_rate", true)
        set(value) { prefs.edit().putBoolean("match_frame_rate", value).apply() }

    /** The channels watched most recently, newest first (adult channels are never kept). */
    var recentChannels: List<String>
        get() = prefs.getString(s("recent_channels"), "")!!.split(',').filter { it.isNotBlank() }
        set(value) { prefs.edit().putString(s("recent_channels"), value.joinToString(",")).apply() }

    /** The group the last channel was played from, so the app opens in that group and not in All channels. */
    var lastGroupId: String
        get() = prefs.getString(s("last_group"), "")!!
        set(value) { prefs.edit().putString(s("last_group"), value).apply() }

    /** Put movies and episodes that were started but not finished in the Google TV home screen's Continue Watching row. */
    var watchNext: Boolean
        get() = prefs.getBoolean("watch_next", false)
        set(value) { prefs.edit().putBoolean("watch_next", value).apply() }

    /** Optional Favourite channels, Recent channels and On now rows on the Google TV home screen. */
    var homeRows: Boolean
        get() = prefs.getBoolean("home_rows", false)
        set(value) { prefs.edit().putBoolean("home_rows", value).apply() }

    /** Text size: 0.85 (small), 1.0 (normal), 1.15 (large) or 1.3 (extra large). Long names fit better when it is smaller. */
    var textScale: Float
        get() = prefs.getFloat("text_scale", 1.0f)
        set(value) { prefs.edit().putFloat("text_scale", value).apply() }

    /** The colour skin: "midnight" (the base), "black", "ocean", "amber" or "violet". */
    var skin: String
        get() = prefs.getString("skin", "midnight")!!
        set(value) { prefs.edit().putString("skin", value).apply() }

    /** Subtitle and audio language picked last (a language code), applied to the next stream. Empty: the stream's own default. */
    var subtitleLanguage: String
        get() = prefs.getString("subtitle_lang", "")!!
        set(value) { prefs.edit().putString("subtitle_lang", value).apply() }
    var audioLanguage: String
        get() = prefs.getString("audio_lang", "")!!
        set(value) { prefs.edit().putString("audio_lang", value).apply() }

    /** With two or more providers: ask which one to use each time the app starts. */
    var askProviderAtStart: Boolean
        get() = prefs.getBoolean("ask_provider", false)
        set(value) { prefs.edit().putBoolean("ask_provider", value).apply() }

    /** Where the app opens: "menu" (the main menu), "live" (Live TV) or "last" (the section used last). */
    var startIn: String
        get() = prefs.getString("start_in", "menu")!!
        set(value) { prefs.edit().putString("start_in", value).apply() }

    /** The section opened last from the main menu: "live", "guide", "movies" or "series". */
    var lastSection: String
        get() = prefs.getString("last_section", "live")!!
        set(value) { prefs.edit().putString("last_section", value).apply() }

    /** Open Live TV on the last channel watched. */
    var resumeLast: Boolean
        get() = prefs.getBoolean("resume_last", true)
        set(value) { prefs.edit().putBoolean("resume_last", value).apply() }

    /** The provider's time zone, remembered because its archive URLs are written in it. */
    var serverTimezone: String
        get() = prefs.getString(s("server_timezone"), "")!!
        set(value) { prefs.edit().putString(s("server_timezone"), value).apply() }

    /** The provider's guide download only works over plain HTTP/1.1 (HTTP/2 gets reset), learned from an earlier update. */
    var guideHttp1: Boolean
        get() = prefs.getBoolean(s("guide_http1"), true) // HTTP/1.1 first, like the Kodi add-on: some providers reset HTTP/2 streams
        set(value) { prefs.edit().putBoolean(s("guide_http1"), value).apply() }

    /** How much of a movie or episode is loaded ahead (live TV is not affected). */
    var vodBuffer: BufferMode
        get() = BufferMode.from(prefs.getString("vod_buffer", null))
        set(value) { prefs.edit().putString("vod_buffer", value.name).apply() }

    /** Animate the picture growing from the small window to full screen and back (a texture surface and a shared-element transition). */
    var smoothTransition: Boolean
        get() = prefs.getBoolean("smooth_transition", true)
        set(value) { prefs.edit().putBoolean("smooth_transition", value).apply() }

    /** Group ids repeat between live, movies and series, so a hidden group is stored as "kind:id". */
    fun groupKey(kind: String, id: String) = "$kind:$id"

    /** Channels and groups hidden from the context menu. Undone from Settings. */
    var hiddenChannels: Set<String>
        get() = prefs.getStringSet(s("hidden_channels"), emptySet())!!.toSet()
        set(value) { prefs.edit().putStringSet(s("hidden_channels"), value).apply() }
    /** The groups the user hid, whether or not they are being shown right now. */
    var storedHiddenGroups: Set<String>
        get() = prefs.getStringSet(s("hidden_groups"), emptySet())!!.toSet()
        set(value) { prefs.edit().putStringSet(s("hidden_groups"), value).apply() }

    /** Hidden groups can be shown again for a while (or until switched off): the time it lasts until, 0 = not showing. Adult groups stay hidden. */
    var revealHiddenUntil: Long
        get() = prefs.getLong(s("reveal_hidden_until"), 0L)
        set(value) { prefs.edit().putLong(s("reveal_hidden_until"), value).apply() }
    val revealingHidden: Boolean get() = revealHiddenUntil > System.currentTimeMillis()

    /** The groups to leave out of the lists right now: none while hidden groups are being shown. */
    var hiddenGroups: Set<String>
        get() = if (revealingHidden) emptySet() else storedHiddenGroups
        set(value) { storedHiddenGroups = value }

    /** [list] without the hidden channels and the channels of hidden groups. */
    fun visibleChannels(list: List<Channel>): List<Channel> {
        val channels = hiddenChannels
        val groups = hiddenGroups
        if (channels.isEmpty() && groups.isEmpty()) return list
        return list.filterNot { it.id in channels || groupKey("live", it.categoryId) in groups }
    }

    /** Format of live channels: "auto" (MPEG-TS, and HLS for a channel that will not play), "ts" or "hls". */
    var liveFormat: String
        get() = prefs.getString("live_format", "auto")!!
        set(value) { prefs.edit().putString("live_format", value).apply() }

    /** At the end of an episode, go on with the next one. */
    var autoplayNext: Boolean
        get() = prefs.getBoolean("autoplay_next", true)
        set(value) { prefs.edit().putBoolean("autoplay_next", value).apply() }

    /** Keep playing in a small window when the app is left (phones and tablets). */
    var pictureInPicture: Boolean
        get() = prefs.getBoolean("picture_in_picture", true)
        set(value) { prefs.edit().putBoolean("picture_in_picture", value).apply() }

    /** The user's own key for The Movie Database ("" when not used). */
    var tmdbKey: String
        get() = prefs.getString("tmdb_token", "")!!
        set(value) { prefs.edit().putString("tmdb_token", value.trim()).apply() }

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

/** Which connection type each guide download attempt uses: true is HTTP/1.1. Starts with what worked last time. */
object GuideAttempts {
    fun http1Flags(prefersHttp1: Boolean): List<Boolean> = if (prefersHttp1) listOf(true, false, true) else listOf(false, true, true)
}
