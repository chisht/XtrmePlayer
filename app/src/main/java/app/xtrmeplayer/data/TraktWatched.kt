package app.xtrmeplayer.data

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/** Provider names carry tags ("EN - Breaking Bad (2008)"). Trakt wants the plain title and year. */
object TraktTitle {
    private val prefixes = listOf(
        Regex("""^\s*\|[^|]{1,8}\|\s*"""),        // |EN| Title
        Regex("""^\s*\[[^\]]{1,8}\]\s*"""),       // [4K] Title
        Regex("""^\s*[A-Z]{2,3}\s*\|\s*"""),      // UK | Title
        Regex("""^\s*[A-Z0-9]{2,4}\s+-\s+"""),   // EN - Title
    )
    private val year = Regex("""[(\[]((?:19|20)\d\d)[)\]]""")

    fun clean(name: String): Pair<String, Int?> {
        var s = name
        repeat(3) { for (p in prefixes) s = p.replaceFirst(s, "") }
        val found = year.find(s)
        val y = found?.groupValues?.get(1)?.toInt()
        if (found != null) s = s.removeRange(found.range)
        return s.trim(' ', '-', '|', ':') to y
    }

    /** Letters and digits only, lower case: "Breaking Bad" and "breaking-bad" match. */
    fun key(title: String): String = title.lowercase().filter { it.isLetterOrDigit() }
}

/** Trakt's watched list, kept on the device so ticks can show without asking Trakt every time. */
class TraktWatched(
    val movies: MutableSet<String> = mutableSetOf(),               // "title key|year"
    val shows: MutableMap<String, MutableSet<String>> = mutableMapOf(), // title key -> "season:episode"
    var fetched: Long = 0,
) {
    val isEmpty get() = movies.isEmpty() && shows.isEmpty()

    fun movieWatched(providerName: String): Boolean {
        val (title, year) = TraktTitle.clean(providerName)
        val k = TraktTitle.key(title)
        if (k.isEmpty()) return false
        return if (year != null) "$k|$year" in movies || "$k|" in movies else movies.any { it.startsWith("$k|") }
    }

    fun episodeWatched(showName: String, season: Int, number: Int): Boolean =
        shows[TraktTitle.key(TraktTitle.clean(showName).first)]?.contains("$season:$number") == true

    /** A watch that was just scrobbled, so it shows at once without waiting for the next sync. */
    fun mark(ref: MediaRef) {
        val k = TraktTitle.key(ref.title)
        if (k.isEmpty()) return
        if (ref.movie) movies += "$k|${ref.year ?: ""}" else shows.getOrPut(k) { mutableSetOf() } += "${ref.season}:${ref.episode}"
    }

    fun replace(watchedMovies: List<WatchedMovie>, watchedShows: List<WatchedShow>, at: Long) {
        movies.clear(); shows.clear()
        watchedMovies.forEach { movies += "${TraktTitle.key(it.title)}|${it.year ?: ""}" }
        watchedShows.forEach { shows.getOrPut(TraktTitle.key(it.title)) { mutableSetOf() } += it.episodes }
        fetched = at
    }

    fun toJson(): String = buildJsonObject {
        put("fetched", fetched)
        put("movies", buildJsonArray { movies.forEach { add(JsonPrimitive(it)) } })
        put("shows", buildJsonObject { shows.forEach { (k, eps) -> put(k, buildJsonArray { eps.forEach { add(JsonPrimitive(it)) } }) } })
    }.toString()

    companion object {
        fun fromJson(text: String): TraktWatched = try {
            val o = Json.parseToJsonElement(text).jsonObject
            TraktWatched(
                (o["movies"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toMutableSet() ?: mutableSetOf(),
                ((o["shows"] as? JsonObject)?.mapValues { (_, v) -> v.jsonArray.map { it.jsonPrimitive.content }.toMutableSet() } ?: emptyMap()).toMutableMap(),
                (o["fetched"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0,
            )
        } catch (_: Exception) { TraktWatched() }
    }
}

/** The cache file. */
class TraktCache(context: Context) {
    private val file = File(context.applicationContext.filesDir, "trakt_watched.json")
    fun load(): TraktWatched = if (file.exists()) TraktWatched.fromJson(file.readText()) else TraktWatched()
    fun save(watched: TraktWatched) { file.writeText(watched.toJson()) }
    fun clear() { file.delete() }
}

/** Downloads the watched list from Trakt into the cache. Returns how many movies and shows. */
suspend fun TraktClient.syncWatched(cache: TraktCache, now: Long = System.currentTimeMillis() / 1000): Pair<Int, Int> {
    val movies = watchedMovies()
    val shows = watchedShows()
    val watched = cache.load()
    watched.replace(movies, shows, now)
    cache.save(watched)
    return movies.size to shows.size
}

/** The local watch record with Trakt's ticks added for movies that were watched elsewhere (local entries win). */
fun overlayMovies(items: List<MediaItem>, local: Map<String, WatchState>, trakt: TraktWatched): Map<String, WatchState> {
    if (trakt.isEmpty) return local
    val out = local.toMutableMap()
    for (item in items) if (item.id !in out && trakt.movieWatched(item.name)) out[item.id] = WatchState("movie:${item.id}", item.name, 0, 0, true, 0)
    return out
}

fun overlayEpisodes(showName: String, episodes: List<Episode>, local: Map<String, WatchState>, trakt: TraktWatched): Map<String, WatchState> {
    if (trakt.isEmpty) return local
    val out = local.toMutableMap()
    for (e in episodes) if (e.id !in out && trakt.episodeWatched(showName, e.season, e.number)) out[e.id] = WatchState("episode:${e.id}", e.title, 0, 0, true, 0, e.seriesId)
    return out
}
