package app.xtrmeplayer.data

import android.content.Context
import android.view.KeyEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Where a key press is read: browsing the lists and guide, or the full-screen live player. Each has its own map. */
enum class KeyContext(val title: String) { BROWSE("Browsing keys (lists, guide, movies, series)"), PLAYER("Full-screen live player keys") }

/** Everything a remote key can be set to do. */
enum class KeyAction(val context: KeyContext, val label: String) {
    PAGE_UP(KeyContext.BROWSE, "Page up"),
    PAGE_DOWN(KeyContext.BROWSE, "Page down"),
    OPTIONS(KeyContext.BROWSE, "Options menu"),
    FAVOURITE(KeyContext.BROWSE, "Add or remove favourite"),
    GROUP_LIST(KeyContext.BROWSE, "Open the group list"),
    NEXT_GROUP(KeyContext.BROWSE, "Next group"),
    PREVIOUS_GROUP(KeyContext.BROWSE, "Previous group"),
    RECALL(KeyContext.BROWSE, "Previous channel (recall)"),
    SEARCH_TITLE(KeyContext.BROWSE, "Search this title or channel"),
    OPEN_SEARCH(KeyContext.BROWSE, "Open search"),
    OPEN_GUIDE(KeyContext.BROWSE, "Open the TV guide"),
    FOCUS_MENU(KeyContext.BROWSE, "Go to the top menu (Live TV, Guide, Movies, Series)"),
    CHANNEL_UP(KeyContext.PLAYER, "Channel up"),
    CHANNEL_DOWN(KeyContext.PLAYER, "Channel down"),
    PLAYER_RECALL(KeyContext.PLAYER, "Previous channel (recall)"),
    INFO(KeyContext.PLAYER, "Show channel and stream info"),
    PLAYER_FAVOURITE(KeyContext.PLAYER, "Add or remove favourite"),
    PLAYER_OPTIONS(KeyContext.PLAYER, "Options menu"),
    SUBTITLES(KeyContext.PLAYER, "Subtitles and audio language"),
}

/**
 * Which keys do what. The same key can be used in both contexts (Fast-forward pages a list but seeks a movie), but inside
 * one context a key does one thing: giving it to an action takes it from the one that had it.
 */
class KeyMap(private val keys: Map<KeyAction, Set<Int>>) {
    fun keysFor(action: KeyAction): Set<Int> = keys[action] ?: emptySet()

    fun resolve(context: KeyContext, keyCode: Int): KeyAction? =
        KeyAction.values().firstOrNull { it.context == context && keyCode in keysFor(it) }

    /** The other action in the same context that already uses [keyCode], if any. */
    fun conflict(action: KeyAction, keyCode: Int): KeyAction? =
        KeyAction.values().firstOrNull { it != action && it.context == action.context && keyCode in keysFor(it) }

    fun add(action: KeyAction, keyCode: Int): KeyMap {
        if (isReserved(keyCode)) return this
        val next = keys.toMutableMap()
        conflict(action, keyCode)?.let { other -> next[other] = keysFor(other) - keyCode }
        next[action] = keysFor(action) + keyCode
        return KeyMap(next)
    }

    fun remove(action: KeyAction, keyCode: Int) = KeyMap(keys + (action to (keysFor(action) - keyCode)))
    fun clear(action: KeyAction) = KeyMap(keys + (action to emptySet()))

    /** Back to the built-in keys for one action (taking them from any action that has since claimed them). */
    fun reset(action: KeyAction): KeyMap = defaults().keysFor(action).fold(clear(action)) { map, key -> map.add(action, key) }

    fun toJson(): String = buildJsonObject {
        KeyAction.values().forEach { action -> put(action.name, buildJsonArray { keysFor(action).sorted().forEach { add(JsonPrimitive(it)) } }) }
    }.toString()

    companion object {
        /** Keys that cannot be reassigned: they are needed to move around, confirm, go back, and type a channel number. */
        fun isReserved(keyCode: Int): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME -> true
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9, in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> true
            else -> false
        }

        fun defaults(): KeyMap = KeyMap(mapOf(
            KeyAction.PAGE_UP to setOf(KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD),
            KeyAction.PAGE_DOWN to setOf(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD),
            KeyAction.OPTIONS to setOf(KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_PROG_BLUE),
            KeyAction.FAVOURITE to setOf(KeyEvent.KEYCODE_PROG_RED),
            KeyAction.GROUP_LIST to setOf(KeyEvent.KEYCODE_PROG_GREEN),
            KeyAction.SEARCH_TITLE to setOf(KeyEvent.KEYCODE_PROG_YELLOW),
            KeyAction.OPEN_SEARCH to setOf(KeyEvent.KEYCODE_SEARCH),
            KeyAction.OPEN_GUIDE to setOf(KeyEvent.KEYCODE_GUIDE),
            KeyAction.CHANNEL_UP to setOf(KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS),
            KeyAction.CHANNEL_DOWN to setOf(KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT),
            KeyAction.PLAYER_RECALL to setOf(KeyEvent.KEYCODE_PROG_GREEN),
            KeyAction.INFO to setOf(KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_PROG_YELLOW),
            KeyAction.PLAYER_FAVOURITE to setOf(KeyEvent.KEYCODE_PROG_RED),
            KeyAction.PLAYER_OPTIONS to setOf(KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_PROG_BLUE),
            KeyAction.SUBTITLES to setOf(KeyEvent.KEYCODE_CAPTIONS, KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK),
        ))

        /** Reads a saved map. Anything missing or unreadable falls back to the built-in keys for that action. */
        fun fromJson(text: String?): KeyMap {
            val built = defaults()
            if (text.isNullOrBlank()) return built
            val saved = try { Json.parseToJsonElement(text).jsonObject } catch (_: Exception) { return built }
            return KeyMap(KeyAction.values().associateWith { action ->
                val array = saved[action.name] as? JsonArray ?: return@associateWith built.keysFor(action)
                array.mapNotNull { (it as? JsonPrimitive)?.intOrNull }.filterNot(::isReserved).toSet()
            })
        }
    }
}

/** The saved key map, kept in memory so every key press does not re-read it. */
object KeyMapStore {
    @Volatile private var cached: KeyMap? = null
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("key_map", Context.MODE_PRIVATE)

    fun get(context: Context): KeyMap = cached ?: synchronized(this) {
        cached ?: KeyMap.fromJson(prefs(context).getString("map", null)).also { cached = it }
    }

    fun save(context: Context, map: KeyMap) {
        prefs(context).edit().putString("map", map.toJson()).apply()
        cached = map
    }
}
