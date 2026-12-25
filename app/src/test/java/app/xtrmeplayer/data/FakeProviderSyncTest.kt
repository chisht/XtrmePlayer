package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/**
 * Runs the real sync (client + adult flagging + SQLite + XMLTV import) against the data from
 * tools/fake_provider.py (exported to src/test/resources/fake_provider; regenerate with
 * `python3 tools/fake_provider.py --export app/src/test/resources/fake_provider`).
 * Bodies are gzipped *without* a Content-Encoding header, like the panel that broke login.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FakeProviderSyncTest {
    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private var guideStatus = 200
    private var failMovies = false

    private fun fixture(name: String) = javaClass.getResourceAsStream("/fake_provider/$name")!!.readBytes()

    /** The fixture's programmes are dated 2099; move them to around now so they fall inside the import window. */
    private fun currentGuide(): ByteArray {
        val fmt = java.text.SimpleDateFormat("yyyyMMddHHmmss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val base = fmt.parse("20991231210000")!!.time
        val start = System.currentTimeMillis() - 3 * 3_600_000L
        return Regex("""(start|stop)="(\d{14}) \+0000"""").replace(String(fixture("xmltv.xml"))) {
            """${it.groupValues[1]}="${fmt.format(java.util.Date(start + fmt.parse(it.groupValues[2])!!.time - base))} +0000""""
        }.toByteArray()
    }
    private fun gzip(bytes: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(bytes) } }.toByteArray()

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PlayerDb.delete(context, "player.db")
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (url.encodedPath) {
                    "/xmltv.php" ->
                        if (guideStatus != 200) MockResponse().setResponseCode(guideStatus)
                        else MockResponse().setBody(Buffer().write(gzip(currentGuide())))
                    "/player_api.php" -> if (failMovies && url.queryParameter("action") == "get_vod_streams") {
                        MockResponse().setResponseCode(500)
                    } else {
                        val file = url.queryParameter("action")?.let { "$it.json" } ?: "account.json"
                        MockResponse().setBody(Buffer().write(gzip(fixture(file))))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        CredentialStore(context).save(Credentials("http://${server.hostName}:${server.port}", "u", "p@ss", "Test/1.0"))
    }

    @After fun tearDown() { server.shutdown(); PlayerDb.get(context).close(); PlayerDb.delete(context, "player.db") }

    private fun sync() = runBlocking { SyncManager(context).refresh() }

    @Test fun syncsCatalogueAndFlagsAdultTheWayTheAddonDoes() {
        val counts = sync()
        val db = PlayerDb.get(context)
        assertEquals(7, counts.live)
        // Hidden: "FOR ADULTS 18+" group, the provider's is_adult flag, "XXX" in a name.
        // Kept: "Adult Swim" cartoons, and a channel that also sits in a second category.
        assertEquals(listOf("101", "102", "104", "106", "107"), db.channels(hideAdult = true).map { it.id })
        assertEquals(7, db.channels().size)
        assertEquals(listOf("1", "2", "4"), db.categories("live", hideAdult = true).map { it.id })
        assertEquals(listOf("10"), db.categories("vod", hideAdult = true).map { it.id })
        // "Sexy Beast" is a film, so only the XXX group's title is hidden.
        assertEquals(listOf("555", "556"), db.media("movies", hideAdult = true).map { it.id })
    }

    @Test fun zappingListStaysInsideTheOpenedGroup() {
        sync()
        val db = PlayerDb.get(context)
        // The bug: up on the first channel wrapped to the previous channel of the *whole* lineup.
        assertEquals(listOf("101", "102", "106"), db.channels("1", false, hideAdult = true).map { it.id })
        assertEquals(listOf("107"), db.channels("2", false, hideAdult = true).map { it.id })
    }

    @Test fun guideImportReportsWhatMatched() {
        sync()
        val db = PlayerDb.get(context)
        // Three guide channels with 27 programmes each. Two match by guide id; "UK | News Two HD" has no
        // guide id and is matched through its display name. "Sport Two" has no guide data at all.
        assertTrue(db.meta("epg_status"), db.meta("epg_status").startsWith("81 programmes, 3 of 7 channels"))
        assertEquals(3, db.epgMatchedChannels())
        val byId = db.channels().first { it.id == "101" }
        val byName = db.channels().first { it.id == "106" }
        val none = db.channels().first { it.id == "107" }
        assertEquals("news1.uk", db.epgKey(byId))
        assertEquals("news2.uk", db.epgKey(byName))
        assertTrue(db.nowNext(byName).isNotEmpty())
        assertEquals(null, db.epgKey(none))
        assertTrue(db.nowNext(none).isEmpty())
    }

    @Test fun failedGuideNeverLosesTheCatalogue() {
        guideStatus = 404
        val counts = sync()
        val db = PlayerDb.get(context)
        assertEquals(7, counts.live)
        assertEquals(7, db.channels().size)
        assertTrue(db.meta("epg_status"), db.meta("epg_status").startsWith("failed:"))
    }

    @Test fun tellsTheScreenWhatItIsDoing() {
        val updates = mutableListOf<SyncProgress>()
        runBlocking { SyncManager(context).refresh(progress = { updates += it }) }
        val stages = updates.map { it.text }
        assertTrue("channels become browsable before the guide finishes", updates.any { it.catalogueReady } && !updates.first().catalogueReady)
        assertTrue(stages.toString(), stages.first().startsWith("Signing in"))
        assertTrue(stages.toString(), stages.any { it.startsWith("Saving 7 channels") })
        assertTrue(stages.toString(), stages.any { it.contains("TV guide") })
        assertEquals("", PlayerDb.get(context).meta("sync_error"))
    }

    @Test fun aFailedMovieListIsReportedNotHidden() {
        failMovies = true
        sync()
        val db = PlayerDb.get(context)
        assertEquals(7, db.channels().size)
        assertTrue(db.meta("sync_warnings"), db.meta("sync_warnings").contains("movies"))
        assertTrue(db.meta("sync_warnings"), db.meta("sync_warnings").contains("500"))
        assertEquals(emptyList<String>(), db.media("movies").map { it.id })
        // series are unaffected and loaded
        assertEquals(listOf("77"), db.media("series").map { it.id })
    }

    @Test fun moviesAndSeriesAreStoredAndFilteredByGroup() {
        sync()
        val db = PlayerDb.get(context)
        assertEquals(listOf("555", "556"), db.media("movies", "10", hideAdult = true).map { it.id })
        assertEquals(listOf("77"), db.media("series", "*", hideAdult = true).map { it.id })
        assertEquals("", db.meta("sync_warnings"))
    }

    @Test fun aListThatFailsLaterKeepsWhatWasStored() {
        sync()
        val db = PlayerDb.get(context)
        val before = db.media("movies").map { it.id }
        assertTrue(before.isNotEmpty())
        failMovies = true
        sync()
        assertEquals(before, db.media("movies").map { it.id })
        assertEquals(listOf("555", "556"), db.media("movies", hideAdult = true).map { it.id })
        assertTrue(db.categories("vod").isNotEmpty())
        assertEquals(7, db.channels().size)
    }

    @Test fun aCancelledUpdateStopsAndChangesNothing() {
        sync()
        val db = PlayerDb.get(context)
        val movies = db.media("movies").size
        val series = db.media("series").size
        runBlocking {
            val job = launch(Dispatchers.IO) {
                val self = coroutineContext[Job]!!
                SyncManager(context).refresh(progress = { if (it.text.contains("movies")) self.cancel() })
            }
            job.join()
            assertTrue(job.isCancelled)
        }
        assertEquals(movies, db.media("movies").size)
        assertEquals(series, db.media("series").size)
    }
}
