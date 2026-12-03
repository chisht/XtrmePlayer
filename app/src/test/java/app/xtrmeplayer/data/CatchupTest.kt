package app.xtrmeplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class CatchupTest {
    private val hour = 3_600_000L
    private val now = 1_700_000_000_000L // 2023-11-14 22:13:20 UTC
    private fun channel(archive: Boolean = true, days: Int = 3) = Channel("1", 1, "News", "", "", "1", 0, archive = archive, archiveDays = days)
    private fun programme(start: Long, length: Long = hour) = Programme("1", start, start + length, "Show", "")

    @Test fun startStringUsesTheProvidersZone() {
        val start = 1_700_000_000_000L
        assertEquals("2023-11-14:22-13", Catchup.startString(start, TimeZone.getTimeZone("UTC")))
        assertEquals("2023-11-15:03-43", Catchup.startString(start, TimeZone.getTimeZone("Asia/Kolkata")))
    }

    @Test fun replayWindowFollowsTheArchiveLength() {
        assertTrue(Catchup.canReplay(channel(days = 3), programme(now - 2 * 24 * hour), now))
        assertFalse(Catchup.canReplay(channel(days = 3), programme(now - 4 * 24 * hour), now))
        assertFalse(Catchup.canReplay(channel(archive = false), programme(now - hour), now))
        assertNull(Catchup.windowStart(channel(archive = false, days = 3), now))
        // The flag is on but the provider gives no length: assume 3 days rather than hiding catch-up.
        assertEquals(now - 3 * 24 * hour, Catchup.windowStart(channel(days = 0), now))
        assertTrue(Catchup.canReplay(channel(days = 0), programme(now - 2 * hour), now))
        assertEquals("Catch-up: available, 3 days", Catchup.describe(channel(days = 3)))
        assertTrue(Catchup.describe(channel(archive = false)).contains("does not offer"))
    }

    @Test fun theProgrammeOnNowCanBeWatchedFromStartButAFutureOneCannot() {
        assertTrue(Catchup.canReplay(channel(), programme(now - hour / 2), now))
        assertFalse(Catchup.canReplay(channel(), programme(now + hour), now))
    }

    @Test fun lengthIsRoundedUpToWholeMinutes() {
        assertEquals(60, Catchup.minutes(programme(now)))
        assertEquals(31, Catchup.minutes(programme(now, 30 * 60_000L + 1)))
        assertEquals(1, Catchup.minutes(programme(now, 0)))
        assertEquals(65, Catchup.minutes(programme(now), Catchup.PAD_MINUTES))
    }

    @Test fun pastComesFromTheArchiveListingAndTheGuideKeepsNowAndLater() {
        val old = programme(now - 5 * hour).copy(title = "Archive A")
        val older = programme(now - 3 * hour).copy(title = "Archive B")
        val guidePast = programme(now - 2 * hour).copy(title = "Guide past")
        val onNow = programme(now - hour / 2).copy(title = "Now")
        val later = programme(now + hour).copy(title = "Later")
        val merged = Catchup.merge(listOf(guidePast, onNow, later), listOf(old, older, onNow), now)
        assertEquals(listOf("Archive A", "Archive B", "Now", "Later"), merged.map { it.title })
        // No archive listing: the guide is used as it is.
        assertEquals(listOf("Guide past", "Now", "Later"), Catchup.merge(listOf(guidePast, onNow, later), emptyList(), now).map { it.title })
    }

    @Test fun guideHistoryOlderThanTheArchiveListingIsKept() {
        val stored = programme(now - 30 * hour).copy(title = "Stored")
        val tooOld = programme(now - 100 * hour).copy(title = "Too old")
        val listed = programme(now - 5 * hour).copy(title = "Listed")
        val merged = Catchup.merge(listOf(tooOld, stored), listOf(listed), now, since = now - 72 * hour)
        assertEquals(listOf("Stored", "Listed"), merged.map { it.title })
    }

    @Test fun providerListingTimesAreNormalised() {
        assertEquals("2026-12-01:21-30", Catchup.normaliseStart("2026-12-01 21:30:00"))
        assertEquals("2026-12-01:21-30", Catchup.normaliseStart("2026-12-01:21-30"))
        assertNull(Catchup.normaliseStart("tonight"))
    }
}
