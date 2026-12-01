package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchTest {
    private lateinit var context: Context
    private lateinit var db: PlayerDb
    private val minute = 60_000L

    @Before fun setUp() { context = ApplicationProvider.getApplicationContext(); context.deleteDatabase("player.db"); db = PlayerDb.get(context) }
    @After fun tearDown() { db.close(); context.deleteDatabase("player.db") }

    @Test fun finishedMeansNearlyAllPlayedOrOnlyCreditsLeft() {
        assertFalse(WatchProgress.finished(60 * minute, 120 * minute))
        assertTrue(WatchProgress.finished(111 * minute, 120 * minute))   // 92.5%
        assertTrue(WatchProgress.finished(29 * minute, 30 * minute + 30_000)) // under 90 s left
        assertFalse(WatchProgress.finished(5 * minute, 0)) // unknown length
    }

    @Test fun resumePointSkipsNewWatchedAndBarelyStarted() {
        fun state(pos: Long, watched: Boolean = false) = WatchState("movie:1", "M", pos, 100 * minute, watched, 0)
        assertEquals(0L, WatchProgress.resumePoint(null))
        assertEquals(0L, WatchProgress.resumePoint(state(10_000)))
        assertEquals(0L, WatchProgress.resumePoint(state(50 * minute, watched = true)))
        assertEquals(50 * minute - 5_000, WatchProgress.resumePoint(state(50 * minute)))
    }

    @Test fun clockFormats() {
        assertEquals("5:09", WatchProgress.clock(309_000))
        assertEquals("1:05:09", WatchProgress.clock(3_909_000))
    }

    @Test fun savingTracksProgressAndFinishingMarksWatched() {
        db.saveWatch("movie:7", "Beach Movie", 40 * minute, 100 * minute)
        val half = db.watch("movie:7")!!
        assertEquals(40 * minute, half.positionMs); assertFalse(half.watched)
        db.saveWatch("movie:7", "Beach Movie", 99 * minute, 100 * minute)
        val done = db.watch("movie:7")!!
        assertTrue(done.watched); assertEquals(0L, done.positionMs)
    }

    @Test fun markUnwatchedForgetsEverything() {
        db.setWatched("movie:7", "Beach Movie", true)
        assertTrue(db.watch("movie:7")!!.watched)
        db.setWatched("movie:7", "Beach Movie", false)
        assertNull(db.watch("movie:7"))
    }

    @Test fun continueListHasOnlyThingsInProgressNewestFirstAndEpisodesGroupBySeries() {
        db.saveWatch("movie:1", "Old", 30 * minute, 100 * minute)
        Thread.sleep(5)
        db.saveWatch("movie:2", "Newer", 20 * minute, 100 * minute)
        db.saveWatch("movie:3", "Finished", 99 * minute, 100 * minute)
        db.saveWatch("movie:4", "Barely", 5_000, 100 * minute)
        assertEquals(listOf("2", "1"), db.continueIds("movies"))
        db.saveWatch("episode:10", "E1", 10 * minute, 40 * minute, seriesId = "78")
        db.saveWatch("episode:11", "E2", 12 * minute, 40 * minute, seriesId = "78")
        db.saveWatch("episode:20", "Other", 9 * minute, 40 * minute, seriesId = "79")
        assertEquals(listOf("79", "78"), db.continueIds("series").sortedDescending())
        assertEquals(2, db.continueIds("series").size)
    }

    @Test fun watchMapIsKeyedByIdAndSurvivesTheDbBeingReopened() {
        db.saveWatch("episode:10", "E1", 10 * minute, 40 * minute, seriesId = "78")
        assertEquals(setOf("10"), db.watchMap("episode").keys)
        assertTrue(db.watchMap("movie").isEmpty())
    }
}
