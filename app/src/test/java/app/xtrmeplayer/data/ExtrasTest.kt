package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.xtrmeplayer.net.LiveStreams
import app.xtrmeplayer.net.XtreamClient
import app.xtrmeplayer.ui.NumberEntry
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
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
class ExtrasTest {
    private lateinit var context: Context
    @Before fun setUp() { context = ApplicationProvider.getApplicationContext(); PlayerDb.delete(context, "player.db"); PlayerDb.delete(context, "player_2.db") }

    @Test fun playlistLinksCarryTheHeadersTheyNeed() {
        val list = M3uParser.parse("""
            #EXTM3U
            #EXTINF:-1,One
            #EXTVLCOPT:http-user-agent=My Player/1.0
            #EXTVLCOPT:http-referrer=https://site.example/a?b=1&c=2
            http://s.example/1.m3u8
            #EXTINF:-1,Two
            http://s.example/2.ts
            #EXTINF:-1,Three
            http://s.example/3.ts|User-Agent=Other/2.0&Referer=https://x.example/
        """.trimIndent().byteInputStream())
        val urls = M3uParser.catalogue(list).urls.values.map(StreamAddress::split)
        assertEquals("http://s.example/1.m3u8" to mapOf("User-Agent" to "My Player/1.0", "Referer" to "https://site.example/a?b=1&c=2"), urls[0])
        assertEquals("http://s.example/2.ts" to emptyMap<String, String>(), urls[1])
        assertEquals("http://s.example/3.ts" to mapOf("User-Agent" to "Other/2.0", "Referer" to "https://x.example/"), urls[2])
        // The channel keeps the id (and so its favourite) it had before headers were read.
        val plain = M3uParser.catalogue(M3uParser.parse("#EXTINF:-1,One\nhttp://s.example/1.m3u8".byteInputStream())).channels.single().id
        assertEquals(plain, M3uParser.catalogue(list).channels.first().id)
    }

    @Test fun aFailingChannelSwitchesToHlsAndBack() {
        val prefs = AppPrefs(context)
        val client = XtreamClient(Credentials("http://p.example", "u", "p"))
        assertTrue(LiveStreams.url(prefs, client, "9").endsWith("9.ts"))
        LiveStreams.tryOther(client, "9")
        assertTrue(LiveStreams.url(prefs, client, "9").endsWith("9.m3u8"))
        assertTrue("only that channel", LiveStreams.url(prefs, client, "8").endsWith("8.ts"))
        LiveStreams.forget(client, "9")
        assertTrue(LiveStreams.url(prefs, client, "9").endsWith("9.ts"))
        prefs.liveFormat = "hls"
        assertTrue(LiveStreams.url(prefs, client, "8").endsWith("8.m3u8"))
    }

    @Test fun thePinIsCheckedAndLocksAfterFiveWrongOnes() {
        val pin = ParentalPin(context)
        assertFalse(pin.isSet)
        pin.set("1234")
        assertTrue(pin.check("1234", 0))
        repeat(5) { assertFalse(pin.check("0000", 1000)) }
        assertFalse("locked", pin.check("1234", 2000))
        assertTrue(pin.check("1234", 62_000))
        assertFalse(ParentalPin.isValid("12")); assertFalse(ParentalPin.isValid("12a4"))
        assertFalse("never stored as typed", context.getSharedPreferences("app_prefs", 0).all.values.any { it.toString().contains("1234") && it.toString().length < 20 })
    }

    @Test fun aBackupHoldsKeysAndEveryProvidersFavouritesButNoSecrets() {
        val store = CredentialStore(context)
        store.save(Credentials("http://secret-host.example", "secretuser", "secretpass"))
        val second = store.add("Two", Credentials("http://other.example", "u2", "p2"))
        PlayerDb.get(context).addFavourites(listOf("a"))
        PlayerDb.get(context, second.dbFile).addFavourites(listOf("b", "c"))
        val prefs = AppPrefs(context)
        prefs.connTestKey = "http://secret-host.example|secretuser"; prefs.tmdbKey = "secretkey"; prefs.textScale = 1.15f
        ParentalPin(context).set("4321")
        KeyMapStore.save(context, KeyMap.defaults().add(KeyAction.OPEN_GUIDE, 300))
        val text = Backup.export(context)
        assertFalse(text, text.contains("secret")); assertFalse(text, text.contains(ParentalPin.KEY))

        PlayerDb.delete(context, "player.db"); PlayerDb.delete(context, second.dbFile)
        prefs.textScale = 1f; KeyMapStore.save(context, KeyMap.defaults())
        val message = Backup.restore(context, text)
        assertTrue(message, message.contains("3 favourites"))
        assertEquals(listOf("a"), PlayerDb.get(context).favouriteIds())
        assertEquals(setOf("b", "c"), PlayerDb.get(context, second.dbFile).favouriteIds().toSet())
        assertEquals(1.15f, prefs.textScale)
        assertTrue(300 in KeyMapStore.get(context).keysFor(KeyAction.OPEN_GUIDE))
        // A file from before still works.
        assertTrue(Backup.restore(context, """{"app":"XtrmePlayer","version":1,"prefs":{},"favourites":["z"]}""").contains("1 favourites"))
        KeyMapStore.save(context, KeyMap.defaults())
    }

    @Test fun tmdbFillsOnlyWhatIsMissing() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody("""{"results":[{"id":1,"title":"Heat Wave","release_date":"1995-01-01"},{"id":2,"title":"Heat","release_date":"1995-12-15"}]}"""))
        server.enqueue(MockResponse().setBody("""{"overview":"From TMDB","release_date":"1995-12-15","runtime":170,"vote_average":7.93,"poster_path":"/p.jpg","backdrop_path":null,
            "genres":[{"name":"Crime"}],"credits":{"cast":[{"name":"A"},{"name":"B"}],"crew":[{"name":"W","job":"Writer"},{"name":"D","job":"Director"}]},
            "videos":{"results":[{"site":"YouTube","type":"Clip","key":"no"},{"site":"YouTube","type":"Trailer","key":"yes"}]}}"""))
        val d = Tmdb("shortkey", OkHttpClient(), server.url("/3/")).complete("EN | Heat (1995)", true, MediaDetails(plot = "From the provider"))!!
        assertEquals("From the provider", d.plot)
        assertEquals("A, B", d.cast); assertEquals("D", d.director); assertEquals("yes", d.trailer); assertEquals("7.9", d.rating)
        assertEquals("https://image.tmdb.org/t/p/w500/p.jpg", d.poster); assertEquals("", d.backdrop)
        val search = server.takeRequest().requestUrl!!
        assertEquals("Heat", search.queryParameter("query")); assertEquals("1995", search.queryParameter("year"))
        assertEquals("/3/movie/2", server.takeRequest().requestUrl!!.encodedPath)
        assertNull("a different film is not a match", Tmdb.pick(JSONArray("""[{"id":1,"title":"Other","release_date":"2001-01-01"}]"""), "Heat", 1995))
        server.shutdown()
    }

    @Test fun readsThePublishedVersion() {
        assertEquals(5L, AppUpdate.parse("""{"versionCode": 5, "versionName": "0.3.5 (abc)", "sha256": "${"a".repeat(64)}"}""")!!.code)
        assertNull(AppUpdate.parse("""{"versionCode": 5, "versionName": "x", "sha256": "short"}"""))
        assertNull(AppUpdate.parse("<html>"))
    }

    @Test fun theNextEpisodeCrossesSeasonsAndStopsAtTheEnd() {
        fun e(id: String, s: Int, n: Int) = Episode(id = id, seriesId = "s", season = s, number = n, title = "", extension = "mp4", plot = "", image = "")
        val list = listOf(e("a", 1, 1), e("b", 1, 2), e("c", 2, 1))
        assertEquals("c", WatchProgress.after(list, "b")?.id)
        assertNull(WatchProgress.after(list, "c")); assertNull(WatchProgress.after(list, "gone"))
    }

    @Test fun longChannelNumbersCanBeTyped() {
        fun c(n: Int) = Channel("$n", n, "", "", "", "1", 0)
        assertEquals(4, NumberEntry.digitsFor(listOf(c(12)))); assertEquals(5, NumberEntry.digitsFor(listOf(c(12), c(10234))))
    }
}
