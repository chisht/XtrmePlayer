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

    /** The earliest programme start that can be replayed, or null when the channel has no archive. */
    fun windowStart(channel: Channel, now: Long): Long? =
        if (channel.archive && channel.archiveDays > 0) now - minOf(channel.archiveDays, MAX_DAYS) * DAY_MS else null

    /** Programmes that have started (finished ones, and the one on now, via "Watch from start") and are still in the archive. */
    fun canReplay(channel: Channel, programme: Programme, now: Long): Boolean {
        val from = windowStart(channel, now) ?: return false
        return programme.start in from..now
    }

    fun minutes(programme: Programme): Int = Math.ceil((programme.stop - programme.start) / 60_000.0).toInt().coerceAtLeast(1)

    /** The provider's start-time format, in the provider's own time zone: 2026-12-01:21-30. */
    fun startString(start: Long, zone: TimeZone): String =
        SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = zone }.format(Date(start))
}
