package app.xtrmeplayer.data

/**
 * The part of a provider's channel name that stays the same across its copies, for "Other versions of this channel".
 * "UK: Sky News HD", "|UK| SKY NEWS FHD" and "Sky News (Backup)" all become "Sky News".
 */
object ChannelName {
    private val prefix = Regex("""^\s*(?:[|\[(]\s*[A-Za-z0-9]{2,4}\s*[|\])]|[A-Za-z]{2,4}\s*(?:[:|]|-\s))\s*""")
    private val brackets = Regex("""[\[(][^\])]*[\])]""")
    private val tags = Regex("""(?i)\b(?:UHD|FHD|HD|SD|4K|8K|HEVC|H\.?26[45]|1080[pi]?|720p?|50fps|60fps|backup|vip)\b""")
    private val junk = Regex("""[|*+★•◉]+""")
    private val spaces = Regex("""\s+""")

    fun base(name: String): String {
        val cleaned = name.replace(prefix, "").replace(brackets, " ").replace(tags, " ").replace(junk, " ")
            .replace(spaces, " ").trim().trimEnd('-', ':', '.').trim()
        return cleaned.ifEmpty { name.trim() }
    }
}
