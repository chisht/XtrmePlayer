package app.xtrmeplayer.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Fills what the provider leaves out of a movie or series page from The Movie Database, with the user's own API key. */
class Tmdb(private val key: String, private val http: OkHttpClient, private val base: HttpUrl = "https://api.themoviedb.org/3/".toHttpUrl()) {
    /** [known] with its empty fields filled in, or null when TMDB does not have the title. Call off the main thread. */
    fun complete(name: String, movie: Boolean, known: MediaDetails): MediaDetails? {
        val (title, yearInName) = TraktTitle.clean(name)
        if (title.isBlank()) return null
        val year = yearInName ?: known.year.toIntOrNull()
        val kind = if (movie) "movie" else "tv"
        val query = mutableMapOf("query" to title)
        if (year != null) query[if (movie) "year" else "first_air_date_year"] = year.toString()
        val match = pick(get("search/$kind", query).optJSONArray("results"), title, year) ?: return null
        return merge(known, get("$kind/${match.getInt("id")}", mapOf("append_to_response" to "credits,videos")))
    }

    private fun get(path: String, query: Map<String, String>): JSONObject {
        val url = base.newBuilder().addPathSegments(path).apply {
            query.forEach { (k, v) -> addQueryParameter(k, v) }
            if (!isToken) addQueryParameter("api_key", key)
        }.build()
        val request = Request.Builder().url(url).apply { if (isToken) header("Authorization", "Bearer $key") }.build()
        http.newCall(request).execute().use { r ->
            if (r.code == 401) throw IOException("TMDB did not accept the API key")
            if (!r.isSuccessful) throw IOException("TMDB returned HTTP ${r.code}")
            return JSONObject(r.body!!.string())
        }
    }
    /** TMDB gives out a short API key and a long read access token; either works. */
    private val isToken = key.length > 60

    companion object {
        private const val IMAGES = "https://image.tmdb.org/t/p/"

        /** The result with the same title; failing that the first one, but only when the year confirms it. A wrong plot is worse than none. */
        fun pick(results: JSONArray?, title: String, year: Int?): JSONObject? {
            val all = (0 until (results?.length() ?: 0)).map { results!!.getJSONObject(it) }
            val wanted = TraktTitle.key(title)
            return all.firstOrNull { r -> listOf("title", "name", "original_title", "original_name").any { TraktTitle.key(r.optString(it)) == wanted } }
                ?: all.firstOrNull()?.takeIf { r -> year != null && (r.optString("release_date") + r.optString("first_air_date")).startsWith(year.toString()) }
        }

        fun merge(known: MediaDetails, t: JSONObject): MediaDetails {
            fun names(list: JSONArray?, limit: Int, keep: (JSONObject) -> Boolean = { true }) =
                (0 until (list?.length() ?: 0)).map { list!!.getJSONObject(it) }.filter(keep).take(limit).joinToString(", ") { it.optString("name") }
            fun image(field: String, size: String) = if (t.isNull(field)) "" else t.optString(field).let { if (it.isBlank()) "" else "$IMAGES$size$it" }
            val credits = t.optJSONObject("credits")
            val videos = t.optJSONObject("videos")?.optJSONArray("results")
            val trailer = (0 until (videos?.length() ?: 0)).map { videos!!.getJSONObject(it) }
                .firstOrNull { it.optString("site") == "YouTube" && it.optString("type") == "Trailer" }?.optString("key").orEmpty()
            val minutes = t.optInt("runtime")
            return known.copy(
                plot = known.plot.ifBlank { t.optString("overview") },
                cast = known.cast.ifBlank { names(credits?.optJSONArray("cast"), 8) },
                director = known.director.ifBlank { names(credits?.optJSONArray("crew"), 3) { it.optString("job") == "Director" } },
                genre = known.genre.ifBlank { names(t.optJSONArray("genres"), 4) },
                year = known.year.ifBlank { (t.optString("release_date").ifBlank { t.optString("first_air_date") }).take(4) },
                rating = known.rating.takeUnless { it.isBlank() || it == "0" } ?: t.optDouble("vote_average", 0.0).let { if (it > 0) "%.1f".format(java.util.Locale.US, it) else "" },
                runtime = known.runtime.ifBlank { if (minutes > 0) "$minutes min" else "" },
                trailer = known.trailer.ifBlank { trailer },
                backdrop = known.backdrop.ifBlank { image("backdrop_path", "w1280") },
                poster = known.poster.ifBlank { image("poster_path", "w500") },
            )
        }
    }
}
