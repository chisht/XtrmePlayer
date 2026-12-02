package app.xtrmeplayer.data

/** Ways to tick many groups at once in Manage groups, since providers have hundreds of them. */
object GroupTicks {
    // "FR | Movies", "US: News", "[UK] Sports", "AR » Sport": the tag before the separator.
    private val tag = Regex("""^\s*(?:[\[(]\s*([^\])]{1,10}?)\s*[\])]|([^|:\u00BB\u00B7\-\u2013]{1,10}?)\s*[|:\u00BB\u00B7])""")

    // "FR Movies", "UK-Sports", "AR 4K": two or three letters (a country code) at the start, then something that is not a letter.
    private val code = Regex("""^\s*[\[(]?\s*([A-Za-z]{2,3})(?![A-Za-z])""")

    fun prefixOf(name: String): String? {
        tag.find(name)?.let { m -> m.groupValues[1].ifBlank { m.groupValues[2] }.trim().uppercase().takeIf { it.isNotEmpty() }?.let { return it } }
        return code.find(name)?.groupValues?.get(1)?.uppercase()
    }

    /** Prefixes found, with how many groups carry each, the biggest first. */
    fun prefixes(names: List<String>): List<Pair<String, Int>> =
        names.mapNotNull(::prefixOf).groupingBy { it }.eachCount().toList().sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })

    /** True when the name has letters outside the Latin alphabet (Arabic, Cyrillic, Greek, Asian scripts, ...). */
    fun otherAlphabet(name: String): Boolean = name.any { ch ->
        ch.isLetter() && Character.UnicodeScript.of(ch.code).let { it != Character.UnicodeScript.LATIN && it != Character.UnicodeScript.COMMON && it != Character.UnicodeScript.INHERITED }
    }
}
