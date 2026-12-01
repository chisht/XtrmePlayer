package app.xtrmeplayer.data

/**
 * How much of a movie or episode the player loads ahead. Normal is the player's own default. Larger levels start a little
 * later and ride out network dips better, and they cap memory so a TV box with a small heap does not run out of it
 * (on very high-bitrate films that cap is what limits the cushion).
 */
enum class BufferMode(
    val label: String,
    val minMs: Int, val maxMs: Int, val startMs: Int, val rebufferMs: Int, val maxBytes: Int,
) {
    NORMAL("Normal", 0, 0, 0, 0, 0),
    LARGE("Large (about 5 s to start, fewer pauses)", 60_000, 120_000, 5_000, 10_000, 96 * 1024 * 1024),
    EXTRA("Extra (about 10 s to start, uses the most memory)", 120_000, 240_000, 10_000, 20_000, 128 * 1024 * 1024);

    /** The player's own defaults apply. */
    val isDefault get() = this == NORMAL

    fun next(): BufferMode = values()[(ordinal + 1) % values().size]

    companion object {
        fun from(name: String?): BufferMode = values().firstOrNull { it.name == name } ?: NORMAL
    }
}
