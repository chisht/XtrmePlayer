package app.xtrmeplayer.data

import android.content.Context
import org.json.JSONObject
import java.io.File

/** What the provider says about one movie or series, for the details page. Every field may be empty. */
data class MediaDetails(
    val plot: String = "",
    val cast: String = "",
    val director: String = "",
    val genre: String = "",
    val year: String = "",
    val rating: String = "",
    val runtime: String = "",
    val trailer: String = "",
    val backdrop: String = "",
    val poster: String = "",
) {
    fun toJson(): String = JSONObject().put("plot", plot).put("cast", cast).put("director", director).put("genre", genre)
        .put("year", year).put("rating", rating).put("runtime", runtime).put("trailer", trailer).put("backdrop", backdrop).put("poster", poster).toString()

    companion object {
        fun fromJson(text: String): MediaDetails? = try {
            val o = JSONObject(text)
            MediaDetails(o.optString("plot"), o.optString("cast"), o.optString("director"), o.optString("genre"), o.optString("year"),
                o.optString("rating"), o.optString("runtime"), o.optString("trailer"), o.optString("backdrop"), o.optString("poster"))
        } catch (_: Exception) { null }
    }
}

/** Details are fetched when a title is opened and kept, so the second visit is instant and nothing is downloaded ahead of time. */
object DetailsCache {
    private fun file(context: Context, kind: String, id: String): File {
        val dir = File(context.cacheDir, "details").apply { mkdirs() }
        return File(dir, "${ProviderState.activeId(context)}_${kind}_${id.filter { it.isLetterOrDigit() }}.json")
    }

    /** Drops cached details not touched for 30 days. */
    fun prune(context: Context) {
        val cutoff = System.currentTimeMillis() - 30L * 24 * 3_600_000
        try { File(context.cacheDir, "details").listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() } } catch (_: Exception) {}
    }

    fun load(context: Context, kind: String, id: String): MediaDetails? =
        file(context, kind, id).takeIf { it.exists() }?.let { MediaDetails.fromJson(it.readText()) }

    fun save(context: Context, kind: String, id: String, details: MediaDetails) {
        try { file(context, kind, id).writeText(details.toJson()) } catch (_: Exception) {}
    }
}
