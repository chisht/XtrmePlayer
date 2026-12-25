package app.xtrmeplayer.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings and favourites as one small JSON file, for reinstalling or moving to another TV. Logins and Trakt keys are not
 * included: they are typed in again (or re-linked), so the file is safe to keep.
 */
object Backup {
    private val secret = Regex("secret|password|token|client|credential|auth", RegexOption.IGNORE_CASE)

    /** The connection test is remembered under "server|username", which is part of a login. */
    private fun isPrivate(key: String) = key == "conn_test_key" || secret.containsMatchIn(key)

    fun export(context: Context): String {
        val prefs = context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        val values = JSONObject()
        for ((key, value) in prefs.all) {
            if (isPrivate(key) || value == null) continue
            val entry = JSONObject()
            when (value) {
                is Boolean -> entry.put("t", "b").put("v", value)
                is Int -> entry.put("t", "i").put("v", value)
                is Long -> entry.put("t", "l").put("v", value)
                is Float -> entry.put("t", "f").put("v", value.toDouble())
                is String -> entry.put("t", "s").put("v", value)
                is Set<*> -> entry.put("t", "set").put("v", JSONArray(value.map { it.toString() }))
                else -> continue
            }
            values.put(key, entry)
        }
        return JSONObject()
            .put("app", "XtrmePlayer").put("version", 1)
            .put("prefs", values)
            .put("favourites", JSONArray(PlayerDb.get(context).favouriteIds()))
            .toString(2)
    }

    /** Applies a file made by [export]. Returns a sentence saying what was restored. */
    fun restore(context: Context, text: String): String {
        val root = try { JSONObject(text) } catch (e: Exception) { return "That is not a backup file." }
        if (root.optString("app") != "XtrmePlayer") return "That is not an XtrmePlayer backup file."
        val prefs = context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        val edit = prefs.edit()
        val values = root.optJSONObject("prefs") ?: JSONObject()
        var count = 0
        for (key in values.keys()) {
            if (isPrivate(key)) continue
            val entry = values.optJSONObject(key) ?: continue
            when (entry.optString("t")) {
                "b" -> edit.putBoolean(key, entry.getBoolean("v"))
                "i" -> edit.putInt(key, entry.getInt("v"))
                "l" -> edit.putLong(key, entry.getLong("v"))
                "f" -> edit.putFloat(key, entry.getDouble("v").toFloat())
                "s" -> edit.putString(key, entry.getString("v"))
                "set" -> edit.putStringSet(key, entry.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() })
                else -> continue
            }
            count++
        }
        edit.apply()
        val favourites = root.optJSONArray("favourites")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        PlayerDb.get(context).addFavourites(favourites)
        return "Restored $count settings and ${favourites.size} favourites."
    }
}
