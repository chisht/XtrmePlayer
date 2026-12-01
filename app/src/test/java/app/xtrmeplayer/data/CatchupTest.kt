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
        assertNull(Catchup.windowStart(channel(days = 0), now))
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

    @Test fun providerListingTimesAreNormalised() {
        assertEquals("2026-12-01:21-30", Catchup.normaliseStart("2026-12-01 21:30:00"))
        assertEquals("2026-12-01:21-30", Catchup.normaliseStart("2026-12-01:21-30"))
        assertNull(Catchup.normaliseStart("tonight"))
    }
}
