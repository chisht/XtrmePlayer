package app.xtrmeplayer.net

import app.xtrmeplayer.data.Credentials
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class XtreamClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: XtreamClient
    private val credentials = Credentials("", "user name", "p@ss/word", "TiviMate/Test")

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        client = XtreamClient(credentials.copy(server = server.url("/").toString()), OkHttpClient())
    }
    @After fun tearDown() = server.shutdown()

    @Test fun loginAndCatalogueUseTiviMateAgent() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active"}}"""))
        client.account()
        val login = server.takeRequest()
        assertEquals("TiviMate/Test", login.getHeader("User-Agent"))
        assertEquals("user name", login.requestUrl?.queryParameter("username"))

        server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"News"}]"""))
        assertEquals("News", client.liveCategories().single().name)
        server.enqueue(MockResponse().setBody("""[{"stream_id":42,"num":7,"name":"BBC News","stream_icon":"logo.png","epg_channel_id":"BBC.UK","category_id":"1","tv_archive":"1","tv_archive_duration":3}]"""))
        val channel = client.liveStreams().single()
        assertEquals("42", channel.id)
        assertEquals(7, channel.number)
        assertEquals("bbc.uk", channel.epgId)
        assertTrue(channel.archive)
    }

    @Test fun normalizesProviderEndpoints() {
        assertEquals("http://example.com:8080/", XtreamClient.normalizeServer("example.com:8080/player_api.php").toString())
        assertEquals("https://example.com/tv", XtreamClient.normalizeServer("https://example.com/tv/xmltv.php").toString())
    }

    @Test fun buildsEncodedPlaybackUrls() {
        assertTrue(client.liveUrl("42").endsWith("/live/user%20name/p%40ss%2Fword/42.ts"))
        assertTrue(client.liveUrl("42", true).endsWith("/live/user%20name/p%40ss%2Fword/42.m3u8"))
        assertTrue(client.movieUrl("9", "mkv").endsWith("/movie/user%20name/p%40ss%2Fword/9.mkv"))
        assertTrue(client.episodeUrl("8", "mp4").endsWith("/series/user%20name/p%40ss%2Fword/8.mp4"))
    }

    @Test fun seriesEpisodesAreFlattenedAndSorted() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"episodes":{"2":[{"id":"22","episode_num":2,"title":"Later","container_extension":"mkv"}],"1":[{"id":"11","episode_num":1,"title":"Pilot","container_extension":"mp4","info":{"plot":"Start"}}]}}"""))
        val episodes = client.seriesInfo("5")
        assertEquals(listOf("11", "22"), episodes.map { it.id })
        assertEquals("Start", episodes.first().plot)
    }

    @Test(expected = XtreamException::class)
    fun explainsRejectedAgent(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403).setBody("denied"))
        client.account()
        Unit
    }

    @Test fun readsGzippedAndBomPrefixedAccountResponse() = runBlocking {
        val json = "\uFEFF" + """{"user_info":{"auth":1,"status":"Active"}}"""
        val gz = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(json.toByteArray()) } }.toByteArray()
        server.enqueue(MockResponse().setBody(okio.Buffer().write(gz)))
        assertEquals("1", client.account()["user_info"]!!.jsonObject["auth"].toString())
    }

    @Test fun shortEpgDecodesBase64AndTimestamps() = runBlocking {
        val title = java.util.Base64.getEncoder().encodeToString("Evening News".toByteArray())
        server.enqueue(MockResponse().setBody("""{"epg_listings":[{"title":"$title","start_timestamp":"1704110400","stop_timestamp":"1704114000","description":""}]}"""))
        val listing = client.shortEpg("42")
        assertEquals("Evening News", listing.single().title)
        assertEquals(1704110400000L, listing.single().start)
        assertEquals(1704114000000L, listing.single().stop)
    }

    @Test fun readsAHugeStreamListOneItemAtATime() = runBlocking {
        val body = buildString {
            append('[')
            for (i in 1..30_000) {
                if (i > 1) append(',')
                append("""{"stream_id":$i,"name":"Movie $i","category_id":"10","container_extension":"mkv"}""")
            }
            append(']')
        }
        server.enqueue(MockResponse().setBody(body))
        val movies = client.vodStreams()
        assertEquals(30_000, movies.size)
        assertEquals("Movie 30000", movies.last().name)
        assertEquals(29_999, movies.last().position)
    }

    @Test fun fallsBackWhenTheListIsAnObjectKeyedById() = runBlocking {
        val body = """{"a":{"series_id":5,"name":"Five","category_id":"1"},"b":{"series_id":6,"name":"Six","category_id":"1"}}"""
        server.enqueue(MockResponse().setBody(body))  // the streaming attempt
        server.enqueue(MockResponse().setBody(body))  // the whole-document fallback
        assertEquals(listOf("Five", "Six"), client.series().map { it.name })
    }

    @Test fun streamsAGzippedListWithABomAndNoContentEncodingHeader() = runBlocking {
        val json = "\uFEFF" + """[{"stream_id":1,"name":"One","category_id":"1"},{"stream_id":2,"name":"Two","category_id":"1"}]"""
        val gz = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(json.toByteArray()) } }.toByteArray()
        server.enqueue(MockResponse().setBody(okio.Buffer().write(gz)))
        assertEquals(listOf("One", "Two"), client.vodStreams().map { it.name })
    }

    @Test fun timeshiftUrlHasMinutesStartTimeAndStream() {
        val url = client.timeshiftUrl("42", "2023-11-14:22-13", 65)
        assertTrue(url, url.endsWith("/timeshift/user%20name/p%40ss%2Fword/65/2023-11-14:22-13/42.ts"))
    }

    @Test fun catchupStartComesFromTheProvidersOwnListing() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"epg_listings":[
            {"title":"QQ==","start":"2023-11-14 21:00:00","start_timestamp":"1699995600"},
            {"title":"Qg==","start":"2023-11-14 22:00:00","start_timestamp":"1699999200"}]}"""))
        assertEquals("2023-11-14:22-00", client.catchupStart("42", 1_699_999_200_000L))
        assertEquals("get_simple_data_table", server.takeRequest().requestUrl?.queryParameter("action"))
        server.enqueue(MockResponse().setBody("""{"epg_listings":[]}"""))
        assertEquals(null, client.catchupStart("42", 1_699_999_200_000L))
    }

    @Test fun archiveListingKeepsOnlyReplayableProgrammes() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"epg_listings":[
            {"title":"QQ==","description":"RA==","start_timestamp":"1699995600","stop_timestamp":"1699999200","has_archive":1},
            {"title":"Qg==","start_timestamp":"1699999200","stop_timestamp":"1700002800","has_archive":0},
            {"title":"Qw==","start_timestamp":"1700002800","stop_timestamp":"1700006400"}]}"""))
        val listing = client.archiveEpg("42")
        assertEquals(listOf("A", "C"), listing.map { it.title })
        assertEquals(1_699_995_600_000L, listing.first().start)
        assertEquals("get_simple_data_table", server.takeRequest().requestUrl?.queryParameter("action"))
    }

    @Test fun seriesEpisodesSentAsAnArrayOfSeasonsAreRead() = runBlocking {
        // PHP writes seasons 0, 1, 2... as an array instead of an object.
        server.enqueue(MockResponse().setBody("""{"episodes":[[{"id":"1","episode_num":1,"title":"Special","season":0}],[{"id":"11","episode_num":1,"title":"Pilot","season":1},{"id":"12","episode_num":2,"title":"Two"}]]}"""))
        val episodes = client.seriesInfo("5")
        assertEquals(listOf("1", "11", "12"), episodes.map { it.id })
        assertEquals(listOf(0, 1, 1), episodes.map { it.season })
    }

    @Test fun seriesEpisodesSentAsOneFlatListAreRead() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"episodes":[{"id":"21","episode_num":1,"title":"A","season":2},{"id":"11","episode_num":1,"title":"B","season":1}]}"""))
        assertEquals(listOf("11" to 1, "21" to 2), client.seriesInfo("5").map { it.id to it.season })
    }

    @Test fun listingTitlesThatAreNotBase64AreKeptAsTheyAre() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"epg_listings":[
            {"title":"Evening News","start_timestamp":"1704110400","stop_timestamp":"1704114000","description":"All the day's stories."},
            {"title":"News","start_timestamp":"1704114000","stop_timestamp":"1704117600","description":""}]}"""))
        val listing = client.shortEpg("42")
        assertEquals(listOf("Evening News", "News"), listing.map { it.title })
        assertEquals("All the day's stories.", listing.first().description)
    }

    @Test fun aWholePastedLinkBecomesTheServerAddress() {
        assertEquals("http://example.com:8080/", XtreamClient.normalizeServer("http://example.com:8080/get.php?username=u&password=p&type=m3u_plus").toString())
        assertEquals("http://example.com:8080/", XtreamClient.normalizeServer("http://example.com:8080/player_api.php?username=u&password=p").toString())
    }
}
