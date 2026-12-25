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
class SearchTest {
    private lateinit var context: Context
    private lateinit var db: PlayerDb

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PlayerDb.delete(context, "player.db")
        db = PlayerDb.get(context)
        db.replaceCatalogue(
            listOf(Category("1", "News", 0), Category("2", "Night", 1, adult = true)), listOf(Category("10", "Action", 0)), emptyList(),
            listOf(
                Channel("10", 1, "BBC News", "", "bbc", "1", 0),
                Channel("11", 2, "UK | News Two HD", "", "", "1", 1),
                Channel("20", 3, "Night News", "", "", "2", 2, adult = true),
                Channel("30", 4, "100% Sports", "", "", "1", 3),
            ),
            listOf(MediaItem("m1", "The News Movie", "", "10", rating = "7"), MediaItem("m2", "Other Film", "", "10")),
            emptyList(),
        )
    }

    @After fun tearDown() { db.close(); PlayerDb.delete(context, "player.db") }

    @Test fun findsChannelsAndHidesAdultOnes() {
        assertEquals(listOf("10", "11"), db.searchChannels("news", hideAdult = true).map { it.id })
        assertEquals(listOf("10", "11", "20"), db.searchChannels("NEWS", hideAdult = false).map { it.id })
    }

    @Test fun wildcardCharactersInTheQueryAreLiteral() {
        assertEquals(listOf("30"), db.searchChannels("100%", hideAdult = false).map { it.id })
        assertEquals(emptyList<String>(), db.searchChannels("_", hideAdult = false).map { it.id })
        assertEquals(emptyList<String>(), db.searchChannels("   ", hideAdult = false).map { it.id })
    }

    @Test fun findsMovies() {
        assertEquals(listOf("m1"), db.searchMedia("movies", "news", hideAdult = true).map { it.id })
        assertEquals(emptyList<String>(), db.searchMedia("series", "news", hideAdult = true).map { it.id })
    }

    @Test fun programmeSearchFindsHitsAndResolvesChannelsByIdAndByName() {
        val utc = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val now = System.currentTimeMillis()
        fun at(offsetMinutes: Int) = utc.format(Date(now + offsetMinutes * 60_000L)) + " +0000"
        val xml = """<tv>
            <channel id="bbc"><display-name>BBC News</display-name></channel>
            <channel id="two.uk"><display-name>News Two</display-name></channel>
            <programme start="${at(-30)}" stop="${at(30)}" channel="bbc"><title>Evening News</title></programme>
            <programme start="${at(60)}" stop="${at(120)}" channel="two.uk"><title>Late News</title></programme>
            <programme start="${at(-30)}" stop="${at(30)}" channel="bbc"><title>Cooking</title></programme>
            <programme start="${at(-300)}" stop="${at(-240)}" channel="bbc"><title>Old News</title></programme>
        </tv>"""
        XmlTvImporter(db).import(xml.byteInputStream(), now)

        val hits = db.programmesMatching("news", now)
        assertEquals(listOf("Evening News", "Late News"), hits.map { it.title }) // the finished one is left out
        val index = SearchIndex(db, db.channels())
        assertEquals(listOf("10"), index.channelsFor("bbc").map { it.id })          // by guide id
        assertEquals(listOf("11"), index.channelsFor("two.uk").map { it.id })       // no guide id: by display name
        assertEquals(emptyList<String>(), index.channelsFor("nothing").map { it.id })
    }

    @Test fun searchHistoryKeepsTheNewestFirstWithoutDuplicates() {
        val prefs = AppPrefs(context)
        prefs.clearSearches("all"); prefs.clearSearches("guide")
        prefs.addSearch("all", "news"); prefs.addSearch("all", "sport"); prefs.addSearch("all", "NEWS"); prefs.addSearch("guide", "film")
        assertEquals(listOf("NEWS", "sport"), prefs.searches("all"))
        assertEquals(listOf("film"), prefs.searches("guide"))
        prefs.removeSearch("all", "sport")
        assertEquals(listOf("NEWS"), prefs.searches("all"))
        repeat(20) { prefs.addSearch("all", "term $it") }
        assertEquals(15, prefs.searches("all").size)
        prefs.clearSearches("all")
        assertEquals(emptyList<String>(), prefs.searches("all"))
    }

    @Test fun whatIsOnNowIsFoundHoweverManyProgrammesAlreadyEnded() {
        val now = System.currentTimeMillis()
        val hour = 3_600_000L
        db.writableDatabase.let { w ->
            fun insert(start: Long, stop: Long) = w.execSQL("INSERT INTO programmes(channel,start,stop,title,description) VALUES('bbc',?,?,'News','')", arrayOf<Any>(start, stop))
            for (i in 1..500) insert(now - (i + 1) * hour / 4, now - i * hour / 4)
            insert(now - 60_000, now + hour)
        }
        assertEquals(1, db.programmesMatching("news", now).size)
        val ended = db.programmesEnded("news", now - 7 * 24 * hour, now, limit = 10)
        assertEquals(10, ended.size)
        assertEquals("the latest first", now - hour / 4, ended.first().stop)
    }
}
