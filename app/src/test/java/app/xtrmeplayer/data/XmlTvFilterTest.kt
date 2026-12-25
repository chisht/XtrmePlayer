package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XmlTvFilterTest {
    private lateinit var context: Context
    private lateinit var db: PlayerDb
    private val now = System.currentTimeMillis()
    private val utc = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    private fun at(minutes: Int) = utc.format(Date(now + minutes * 60_000L)) + " +0000"
    private fun programme(channel: String, minutes: Int, title: String) =
        """<programme start="${at(minutes)}" stop="${at(minutes + 30)}" channel="$channel"><title>$title</title></programme>"""

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PlayerDb.delete(context, "player.db")
        db = PlayerDb.get(context)
        // An import keeps what already aired from the table it replaces, so every test starts from an empty guide.
        db.writableDatabase.execSQL("DELETE FROM programmes")
    }
    @After fun tearDown() { db.close(); PlayerDb.delete(context, "player.db") }

    @Test fun keepsOnlyProgrammesForChannelsTheUserHas() {
        val xml = """<tv>
            <channel id="a"><display-name>BBC One</display-name></channel>
            <channel id="b"><display-name>Not Mine</display-name></channel>
            <channel id="x.uk"><display-name>News Two</display-name></channel>
            ${programme("a", 0, "One")}${programme("b", 0, "Two")}${programme("x.uk", 0, "Three")}
            ${programme("a", 60 * 24 * 5, "Too far ahead")}
        </tv>"""
        val kept = XmlTvImporter(db).import(xml.byteInputStream(), now, wantedIds = setOf("a"), wantedNames = setOf(epgName("UK | News Two HD")))
        assertEquals(2, kept) // "a" by id, "x.uk" by display name; "b" and the far-future programme are dropped
        assertEquals(2L, db.programmeCount())
    }

    @Test fun keepsThreeDaysOfPastProgrammesForCatchup() {
        val xml = """<tv><channel id="a"><display-name>A</display-name></channel>
            ${programme("a", -60 * 24 * 2, "Two days ago")}${programme("a", -60 * 24 * 4, "Four days ago")}
        </tv>"""
        val kept = XmlTvImporter(db).import(xml.byteInputStream(), now)
        assertEquals(1, kept)
    }

    @Test fun importsMoreThanOneChunkAndReportsProgress() {
        val body = (0 until 12_000).joinToString("") { programme("a", it % 600, "P$it") }
        val seen = mutableListOf<Int>()
        val kept = XmlTvImporter(db).import("<tv><channel id=\"a\"><display-name>A</display-name></channel>$body</tv>".byteInputStream(), now, onProgress = { seen += it })
        assertEquals(12_000, kept)
        assertEquals(12_000L, db.programmeCount())
        assertEquals(listOf(5000, 10000), seen)
    }

    @Test fun keepsWhatAlreadyAiredWhenTheNextGuideFileStartsAtNow() {
        fun guide(vararg items: String) = "<tv><channel id=\"a\"><display-name>BBC One</display-name></channel>${items.joinToString("")}</tv>"
        XmlTvImporter(db).import(guide(programme("a", -120, "Earlier"), programme("a", 0, "Now")).byteInputStream(), now, wantedIds = setOf("a"), wantedNames = emptySet())
        XmlTvImporter(db).import(guide(programme("a", 0, "Now"), programme("a", 30, "Next")).byteInputStream(), now, wantedIds = setOf("a"), wantedNames = emptySet())
        val titles = db.readableDatabase.rawQuery("SELECT title FROM programmes ORDER BY start", null).use { c ->
            generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList()
        }
        assertEquals(listOf("Earlier", "Now", "Next"), titles) // the past survives the next import, nothing is doubled
    }
}
