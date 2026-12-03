package app.xtrmeplayer.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Catch-up (the provider's archive): which programmes can be replayed, and how the provider wants them asked for. */
object Catchup {
    private const val DAY_MS = 86_400_000L
    /** The list never reaches back further than this, however long the provider keeps its archive. */
    private const val MAX_DAYS = 7

    /** Assumed archive length when a provider turns the archive on but does not say how many days it keeps. */
    private const val DEFAULT_DAYS = 3

    /** "\u21BA 3d" for the list: the channel has a catch-up archive, and how many days of it. Null for a channel without one. */
    fun badge(channel: Channel): String? = when {
        !channel.archive -> null
        channel.archiveDays > 0 -> "\u21BA ${minOf(channel.archiveDays, 99)}d"
        else -> "\u21BA"
    }

    /**
     * The earliest programme start that can be replayed, or null when the channel has no archive. The provider's archive
     * flag is what counts: some providers switch it on but leave the number of days empty or 0.
     */
    fun windowStart(channel: Channel, now: Long): Long? {
        if (!channel.archive) return null
        val days = if (channel.archiveDays > 0) channel.archiveDays else DEFAULT_DAYS
        return now - minOf(days, MAX_DAYS) * DAY_MS
    }

    /** What to tell the user about a channel's archive (menu text). */
    fun describe(channel: Channel): String = when {
        !channel.archive -> "Catch-up: the provider does not offer it for this channel"
        channel.archiveDays > 0 -> "Catch-up: available, ${channel.archiveDays} days"
        else -> "Catch-up: available (the provider gives no length, assuming $DEFAULT_DAYS days)"
    }

    /** Programmes that have started (finished ones, and the one on now, via "Watch from start") and are still in the archive. */
    fun canReplay(channel: Channel, programme: Programme, now: Long): Boolean {
        val from = windowStart(channel, now) ?: return false
        return programme.start in from..now
    }

    /** Extra minutes asked for after the scheduled end, because programmes often overrun (the Kodi add-on pads by 5 too). */
    const val PAD_MINUTES = 5

    /**
     * The schedule with its past part taken from the provider's archive listing, because that is the part the provider can
     * replay. The guide keeps what is on now and later. With no archive listing the guide is left as it is.
     */
    fun merge(guide: List<Programme>, archive: List<Programme>, now: Long, since: Long = 0L): List<Programme> {
        val past = archive.filter { it.stop <= now }
        if (past.isEmpty()) return guide
        // The archive listing may only reach back part of the way (some providers list just today); the guide's own stored
        // history fills the older part, within the replay window.
        val earliest = past.minOf { it.start }
        val older = guide.filter { it.stop <= now && it.start < earliest && it.start >= since }
        return (older + past + guide.filter { it.stop > now }).sortedBy { it.start }
    }

    fun minutes(programme: Programme, pad: Int = 0): Int =
        (Math.ceil((programme.stop - programme.start) / 60_000.0).toInt() + pad).coerceAtLeast(1)

    private val listingTime = Regex("""^(\d{4}-\d{2}-\d{2})[ :](\d{2})[:\-](\d{2})""")

    /** The provider's own listing time ("2026-12-01 21:30:00" or "2026-12-01:21-30") in the archive URL format, or null. */
    fun normaliseStart(text: String): String? =
        listingTime.find(text.trim())?.destructured?.let { (day, hour, minute) -> "$day:$hour-$minute" }

    /** The provider's start-time format, in the provider's own time zone: 2026-12-01:21-30. */
    fun startString(start: Long, zone: TimeZone): String =
        SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = zone }.format(Date(start))
}
