package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XmlTvImporterTest {
    private val now = 1704110400000L
    private lateinit var context: Context

    @Before fun setUp() { context = ApplicationProvider.getApplicationContext(); PlayerDb.delete(context, "player.db") }
    @After fun tearDown() { PlayerDb.get(context).close(); PlayerDb.delete(context, "player.db") }

    @Test fun importsGzipAndKeepsNowNextFast() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?><tv>
            <channel id="BBC.UK"><display-name>BBC</display-name></channel>
            <programme start="20240101120000 +0000" stop="20240101130000 +0000" channel="BBC.UK"><title>News</title><desc>World news</desc></programme>
            <programme start="20240101130000 +0000" stop="20240101140000 +0000" channel="BBC.UK"><title>Weather</title></programme>
            </tv>""".toByteArray()
        val gz = ByteArrayOutputStream().also { GZIPOutputStream(it).use { out -> out.write(xml) } }.toByteArray()
        val db = PlayerDb.get(context)
        val count = XmlTvImporter(db).import(ByteArrayInputStream(gz), now)
        assertEquals(2, count)
        assertEquals(2, db.programmeCount())
        val listings = db.nowNext("bbc.uk", now + 60_000)
        assertEquals(listOf("News", "Weather"), listings.map { it.title })
        assertEquals("World news", listings.first().description)
        assertTrue(db.programmes("BBC.UK", now, now + 7200_000).isNotEmpty())
    }
}
