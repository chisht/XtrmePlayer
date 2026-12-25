package app.xtrmeplayer.data

/** What the app remembers about one movie or episode. [key] is "movie:<id>" or "episode:<id>". */
data class WatchState(
    val key: String,
    val title: String,
    val positionMs: Long,
    val durationMs: Long,
    val watched: Boolean,
    val updated: Long,
    val seriesId: String = "",
)

/** The rules for when something counts as watched and where it resumes. */
object WatchProgress {
    /** The episode that follows [id], or null for the last one (or one that is not in the list). */
    fun after(episodes: List<Episode>, id: String): Episode? {
        val at = episodes.indexOfFirst { it.id == id }
        return if (at < 0) null else episodes.getOrNull(at + 1)
    }

    private const val FINISHED_FRACTION = 0.92
    private const val CREDITS_MS = 90_000L
    private const val MIN_RESUME_MS = 30_000L
    private const val REWIND_MS = 5_000L

    /** Watched once nearly all of it has played (the end is mostly credits). */
    fun finished(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0 && (positionMs >= durationMs * FINISHED_FRACTION || durationMs - positionMs < CREDITS_MS)

    /** Where to start: 0 for something new, watched, or barely started; otherwise a little before where it stopped. */
    fun resumePoint(state: WatchState?): Long =
        if (state == null || state.watched || state.positionMs < MIN_RESUME_MS) 0 else state.positionMs - REWIND_MS

    fun inProgress(state: WatchState?): Boolean = state != null && !state.watched && state.positionMs >= MIN_RESUME_MS

    /** "1:05:09" or "5:09". */
    fun clock(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600; val m = total / 60 % 60; val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
