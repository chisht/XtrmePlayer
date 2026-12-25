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
    /** TMDB has been asked for what the provider left out. */
    val completed: Boolean = false,
) {
    fun toJson(): String = JSONObject().put("plot", plot).put("cast", cast).put("director", director).put("genre", genre)
        .put("year", year).put("rating", rating).put("runtime", runtime).put("trailer", trailer).put("backdrop", backdrop).put("poster", poster).put("completed", completed).toString()

    companion object {
        fun fromJson(text: String): MediaDetails? = try {
            val o = JSONObject(text)
            MediaDetails(o.optString("plot"), o.optString("cast"), o.optString("director"), o.optString("genre"), o.optString("year"),
                o.optString("rating"), o.optString("runtime"), o.optString("trailer"), o.optString("backdrop"), o.optString("poster"), o.optBoolean("completed"))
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
        EpisodeCache.prune(context)
    }

    fun load(context: Context, kind: String, id: String): MediaDetails? =
        file(context, kind, id).takeIf { it.exists() }?.let { MediaDetails.fromJson(it.readText()) }

    fun save(context: Context, kind: String, id: String, details: MediaDetails) {
        try { file(context, kind, id).writeText(details.toJson()) } catch (_: Exception) {}
    }
}

/**
 * The bulky part of a series' episodes (plot, picture, duration, rating), gzip-compressed in one cache file per series. It is
 * read only when that series is opened and dropped after 30 days unused; the database keeps just ids, numbers, titles and dates.
 */
object EpisodeCache {
    private fun file(context: Context, seriesId: String): File {
        val dir = File(context.cacheDir, "episodes").apply { mkdirs() }
        return File(dir, "${ProviderState.activeId(context)}_${seriesId.filter { it.isLetterOrDigit() }}.json.gz")
    }

    fun save(context: Context, seriesId: String, episodes: List<Episode>) {
        try {
            val root = JSONObject().put(FETCHED, System.currentTimeMillis())
            episodes.forEach { e ->
                root.put(e.id, JSONObject().put("p", e.plot).put("i", e.image).put("d", e.duration).put("r", e.rating))
            }
            java.util.zip.GZIPOutputStream(file(context, seriesId).outputStream()).use { it.write(root.toString().toByteArray()) }
        } catch (_: Exception) {}
    }

    /** The episodes with their cached details filled in, or null when there is no cache (so the list must be fetched again). */
    fun merge(context: Context, seriesId: String, episodes: List<Episode>): List<Episode>? = try {
        val f = file(context, seriesId)
        if (!f.exists()) null else {
            val root = JSONObject(java.util.zip.GZIPInputStream(f.inputStream()).use { String(it.readBytes()) })
            f.setLastModified(System.currentTimeMillis())
            episodes.map { e ->
                val o = root.optJSONObject(e.id)
                if (o == null) e else e.copy(plot = o.optString("p"), image = o.optString("i"), duration = o.optString("d"), rating = o.optString("r"))
            }
        }
    } catch (_: Exception) { null }

    /** True when the list was downloaded a while ago (or by a version that did not note when): new episodes may be out. */
    fun isStale(context: Context, seriesId: String): Boolean = try {
        val root = JSONObject(java.util.zip.GZIPInputStream(file(context, seriesId).inputStream()).use { String(it.readBytes()) })
        System.currentTimeMillis() - root.optLong(FETCHED) > REFRESH_MS
    } catch (_: Exception) { true }

    private const val FETCHED = "_fetched"
    private const val REFRESH_MS = 12 * 3_600_000L

    fun prune(context: Context) {
        val cutoff = System.currentTimeMillis() - 30L * 24 * 3_600_000
        try { File(context.cacheDir, "episodes").listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() } } catch (_: Exception) {}
    }
}
