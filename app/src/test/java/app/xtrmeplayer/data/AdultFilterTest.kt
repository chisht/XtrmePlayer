package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AdultFilterTest {
    private lateinit var context: Context

    @Before fun setUp() { context = ApplicationProvider.getApplicationContext(); context.deleteDatabase("player.db") }
    @After fun tearDown() { PlayerDb.get(context).close(); context.deleteDatabase("player.db") }

    @Test fun detectsAdultNamesWithoutHittingNormalOnes() {
        listOf("XXX Channels", "Adult 18+", "ADULTS ONLY", "Erotica HD", "Porn Hub TV", "Sex & Love").forEach { assertTrue(it, AdultFilter.isAdult(it)) }
        listOf("Essex News", "UK | Sports", "Sussex Radio", "Kids", "Adulthood Documentary", "Movies 1980s").forEach { assertFalse(it, AdultFilter.isAdult(it)) }
    }

    @Test fun hidesAdultCategoriesAndTheirChannelsButNotOthers() {
        val db = PlayerDb.get(context)
        db.replaceCatalogue(
            listOf(Category("1", "UK | News", 0), Category("2", "XXX Adult", 1)), emptyList(), emptyList(),
            listOf(
                Channel("10", 1, "BBC News", "", "bbc", "1", 0),
                Channel("20", 2, "Night Channel", "", "", "2", 1),
                Channel("30", 3, "Sneaky XXX TV", "", "", "1", 2),
            ),
            emptyList(), emptyList(),
        )
        assertEquals(listOf("1"), db.categories("live", hideAdult = true).map { it.id })
        assertEquals(listOf("10"), db.channels(hideAdult = true).map { it.id })
        assertEquals(listOf("10", "20", "30"), db.channels().map { it.id })
        // Zapping is scoped to the group that was opened.
        assertEquals(listOf("10", "30"), db.channels("1").map { it.id })
    }

    @Test fun refusesAnEmptyGuideAndKeepsTheOldOne() {
        val db = PlayerDb.get(context)
        val importer = XmlTvImporter(db)
        val now = 1704110400000L
        val good = """<tv><programme start="20240101120000 +0000" stop="20240101130000 +0000" channel="a"><title>News</title></programme></tv>"""
        assertEquals(1, importer.import(good.byteInputStream(), now))
        try {
            importer.import("<tv></tv>".byteInputStream(), now)
            org.junit.Assert.fail("expected an empty guide to be rejected")
        } catch (_: app.xtrmeplayer.net.XtreamException) {}
        assertEquals(1L, db.programmeCount())
    }
}
