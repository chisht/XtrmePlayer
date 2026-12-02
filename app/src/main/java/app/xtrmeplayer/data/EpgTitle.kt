package app.xtrmeplayer.data

/**
 * Provider guides often tag a programme's title with a small raised marker ("Show Name" followed by the raised letters
 * for Live, or "(Live)"). On a channel with catch-up that tag stays on the replay, where it is wrong, and it clutters every
 * row. It is dropped from what is shown; the programme itself is unchanged.
 */
object EpgTitle {
    private val raisedLetters = Regex("[\\s]*[\\u02B0-\\u02B8\\u02E0-\\u02E4\\u1D2C-\\u1D6A\\u1D78\\u1D9B-\\u1DBF\\u2071\\u207F]+$")
    private val bracketed = Regex("\\s*[(\\[]\\s*live\\s*[)\\]]\\s*$", RegexOption.IGNORE_CASE)

    fun clean(title: String): String {
        val cleaned = title.replace(raisedLetters, "").replace(bracketed, "").trim()
        return cleaned.ifBlank { title }
    }
}
