package app.xtrmeplayer.data

import java.io.InputStream
import java.security.MessageDigest

data class M3uEntry(val name: String, val url: String, val logo: String, val tvgId: String, val group: String, val number: Int,
    /** Request headers the playlist asks for, as "User-Agent=...&Referer=...". */ val headers: String = "")
data class M3uPlaylist(val entries: List<M3uEntry>, val epgUrl: String)

/** What the playlist becomes in the app: groups, channels, movies, and the link of every one of them. */
data class PlaylistCatalogue(
    val liveCategories: List<Category>, val vodCategories: List<Category>,
    val channels: List<Channel>, val movies: List<MediaItem>, val urls: Map<String, String>,
)

/** A link with the request headers it needs, written the way playlists do: http://...|User-Agent=...&Referer=... */
object StreamAddress {
    fun encode(headers: Map<String, String>) = headers.entries.joinToString("&") { (k, v) -> "$k=" + java.net.URLEncoder.encode(v, "UTF-8") }

    fun split(address: String): Pair<String, Map<String, String>> {
        val at = address.indexOf('|')
        if (at < 0) return address to emptyMap()
        val headers = address.substring(at + 1).split('&').mapNotNull { part ->
            val name = part.substringBefore('=', "").trim()
            val raw = part.substringAfter('=').trim()
            val value = try { if ('%' in raw || ('+' in raw && ' ' !in raw)) java.net.URLDecoder.decode(raw, "UTF-8") else raw } catch (_: IllegalArgumentException) { raw }
            // Only what is safe to put in a request: a stray character would make the request itself fail.
            if (name.isEmpty() || name.any { !(it.isLetterOrDigit() || it == '-') || it.code > 126 } || value.any { it.code !in 32..126 }) null else name to value
        }.toMap()
        return address.substring(0, at).trim() to headers
    }
}

object M3uParser {
    private val attribute = Regex("""([A-Za-z0-9_.-]+)="([^"]*)"""")
    private val movieGroup = Regex("""movie|vod|film|cinema|kino|pel[ií]cul""", RegexOption.IGNORE_CASE)
    private val movieFile = Regex("""\.(mp4|mkv|avi|mov|m4v)$""", RegexOption.IGNORE_CASE)

    fun parse(input: InputStream): M3uPlaylist {
        val entries = mutableListOf<M3uEntry>()
        var epg = ""
        var pending: Map<String, String>? = null
        var name = ""
        var group = ""
        val headers = LinkedHashMap<String, String>()
        input.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (raw in lines) {
                val line = raw.trim().trimStart('\uFEFF')
                when {
                    line.isEmpty() -> {}
                    line.startsWith("#EXTM3U", ignoreCase = true) -> {
                        val attrs = attributes(line)
                        epg = (attrs["url-tvg"] ?: attrs["x-tvg-url"] ?: attrs["tvg-url"] ?: "").substringBefore(',').trim()
                    }
                    line.startsWith("#EXTINF", ignoreCase = true) -> {
                        val comma = titleComma(line)
                        pending = attributes(if (comma > 0) line.substring(0, comma) else line)
                        name = if (comma > 0) line.substring(comma + 1).trim() else ""
                        group = pending["group-title"].orEmpty()
                    }
                    line.startsWith("#EXTGRP:", ignoreCase = true) -> if (group.isBlank()) group = line.substringAfter(':').trim()
                    line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                        val option = line.substringAfter(':')
                        when (option.substringBefore('=').trim().lowercase()) {
                            "http-user-agent" -> headers["User-Agent"] = option.substringAfter('=').trim()
                            "http-referrer", "http-referer" -> headers["Referer"] = option.substringAfter('=').trim()
                        }
                    }
                    line.startsWith("#") -> {}
                    else -> {
                        val attrs = pending
                        if (attrs != null) {
                            val title = name.ifBlank { attrs["tvg-name"].orEmpty() }.ifBlank { line }
                            entries += M3uEntry(title, line, attrs["tvg-logo"].orEmpty(), attrs["tvg-id"].orEmpty(),
                                group, attrs["tvg-chno"]?.toIntOrNull() ?: 0, StreamAddress.encode(headers))
                        }
                        pending = null; name = ""; group = ""; headers.clear()
                    }
                }
            }
        }
        return M3uPlaylist(entries, epg)
    }

    /** The comma before the title: the first one outside quotes, since both titles ("News, Weather") and group names can hold commas. */
    private fun titleComma(line: String): Int {
        var quoted = false
        line.forEachIndexed { i, c -> if (c == '"') quoted = !quoted else if (c == ',' && !quoted) return i }
        return line.lastIndexOf(',') // a stray quote
    }

    private fun attributes(text: String): Map<String, String> =
        attribute.findAll(text).associate { it.groupValues[1].lowercase() to it.groupValues[2] }

    /** Playlists do not say what a link is: films and shows sit in groups named like movies, or point at a video file. */
    fun isMovie(entry: M3uEntry): Boolean =
        movieGroup.containsMatchIn(entry.group) || movieFile.containsMatchIn(entry.url.substringBefore('?').substringBefore('#'))

    private fun idFor(url: String) = "m" + MessageDigest.getInstance("MD5").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)

    fun catalogue(playlist: M3uPlaylist): PlaylistCatalogue {
        val liveGroups = LinkedHashMap<String, Category>()
        val vodGroups = LinkedHashMap<String, Category>()
        val channels = mutableListOf<Channel>()
        val movies = mutableListOf<MediaItem>()
        val urls = LinkedHashMap<String, String>()
        playlist.entries.forEach { e ->
            val id = idFor(e.url)
            if (urls.containsKey(id)) return@forEach
            urls[id] = if (e.headers.isBlank() || '|' in e.url) e.url else "${e.url}|${e.headers}" // the id stays that of the plain link
            val groupName = e.group.ifBlank { "Other" }
            if (isMovie(e)) {
                val category = vodGroups.getOrPut(groupName) { Category("V${vodGroups.size}", groupName, vodGroups.size) }
                movies += MediaItem(id = id, name = e.name, image = e.logo, categoryId = category.id,
                    extension = e.url.substringBefore('?').substringAfterLast('.', "mp4").lowercase().take(5), position = movies.size)
            } else {
                val category = liveGroups.getOrPut(groupName) { Category("L${liveGroups.size}", groupName, liveGroups.size) }
                channels += Channel(id = id, number = if (e.number > 0) e.number else channels.size + 1, name = e.name, logo = e.logo,
                    epgId = e.tvgId.trim().lowercase(), categoryId = category.id, position = channels.size)
            }
        }
        return PlaylistCatalogue(liveGroups.values.toList(), vodGroups.values.toList(), channels, movies, urls)
    }
}
