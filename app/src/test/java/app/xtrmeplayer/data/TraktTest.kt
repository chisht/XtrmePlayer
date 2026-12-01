package app.xtrmeplayer.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TraktTest {
    private class Memory(var account: TraktAccount) : TraktTokens {
        override fun load() = account
        override fun save(account: TraktAccount) { this.account = account }
    }

    private lateinit var server: MockWebServer
    private lateinit var tokens: Memory
    private lateinit var client: TraktClient
    private var clock = 1_700_000_000L

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        tokens = Memory(TraktAccount(clientId = "cid", clientSecret = "sec"))
        client = TraktClient(tokens, base = server.url("/").toString(), now = { clock })
    }
    @After fun tearDown() = server.shutdown()

    private fun reply(code: Int, body: String = "") = MockResponse().setResponseCode(code).setBody(body)

    @Test fun linkingWaitsForTheCodeThenStoresTokensAndUsername() = runBlocking {
        server.enqueue(reply(200, """{"device_code":"dev","user_code":"ABCD1234","verification_url":"https://trakt.tv/activate","expires_in":600,"interval":5}"""))
        val code = client.deviceCode()!!
        assertEquals("ABCD1234", code.userCode)
        val first = server.takeRequest()
        assertEquals("/oauth/device/code", first.path)
        assertTrue(first.body.readUtf8().contains("\"client_id\":\"cid\""))

        server.enqueue(reply(400))
        assertTrue(client.pollToken(code) is TraktPoll.Pending)
        server.enqueue(reply(200, """{"access_token":"tok1","refresh_token":"ref1","expires_in":86400,"created_at":$clock}"""))
        server.enqueue(reply(200, """{"user":{"username":"sam"}}"""))
        assertTrue(client.pollToken(code) is TraktPoll.Linked)
        assertEquals("tok1", tokens.account.accessToken)
        assertEquals("sam", tokens.account.username)
        assertTrue(tokens.account.linked)
    }

    @Test fun requestsCarryTheClientIdAndBearerToken() = runBlocking {
        tokens.account = tokens.account.copy(accessToken = "tok1", refreshToken = "ref1", createdAt = clock, expiresIn = 86400)
        server.enqueue(reply(200, "[]"))
        client.watchedMovies()
        val request = server.takeRequest()
        assertEquals("cid", request.getHeader("trakt-api-key"))
        assertEquals("Bearer tok1", request.getHeader("Authorization"))
        assertEquals("2", request.getHeader("trakt-api-version"))
    }

    @Test fun anExpiredTokenIsRefreshedFirstAndA401IsRetriedOnce() = runBlocking {
        tokens.account = tokens.account.copy(accessToken = "old", refreshToken = "ref1", createdAt = clock - 90_000, expiresIn = 86400)
        server.enqueue(reply(200, """{"access_token":"new","refresh_token":"ref2","expires_in":86400}"""))
        server.enqueue(reply(200, "[]"))
        client.watchedMovies()
        assertEquals("/oauth/token", server.takeRequest().path)
        assertEquals("Bearer new", server.takeRequest().getHeader("Authorization"))
        assertEquals("ref2", tokens.account.refreshToken)

        server.enqueue(reply(401)); server.enqueue(reply(200, """{"access_token":"newer","refresh_token":"ref3","expires_in":86400}""")); server.enqueue(reply(200, "[]"))
        client.watchedMovies()
        assertEquals("newer", tokens.account.accessToken)
    }

    @Test fun parsesWatchedMoviesAndShows() = runBlocking {
        tokens.account = tokens.account.copy(accessToken = "t", createdAt = clock, expiresIn = 86400)
        server.enqueue(reply(200, """[{"plays":1,"movie":{"title":"Inception","year":2010,"ids":{"tmdb":27205}}}]"""))
        assertEquals(listOf(WatchedMovie("Inception", 2010)), client.watchedMovies())
        server.enqueue(reply(200, """[{"show":{"title":"Breaking Bad","year":2008},"seasons":[{"number":1,"episodes":[{"number":1},{"number":2}]},{"number":0,"episodes":[{"number":1}]}]}]"""))
        assertEquals(setOf("1:1", "1:2"), client.watchedShows().single().episodes)
    }

    @Test fun scrobbleBodiesForAMovieAndAnEpisode() = runBlocking {
        tokens.account = tokens.account.copy(accessToken = "t", createdAt = clock, expiresIn = 86400)
        server.enqueue(reply(201, "{}"))
        client.scrobble("start", MediaRef(true, "Inception", 2010), 12.3456)
        val movie = server.takeRequest()
        assertEquals("/scrobble/start", movie.path)
        val body = kotlinx.serialization.json.Json.parseToJsonElement(movie.body.readUtf8()).jsonObject
        assertEquals("Inception", body["movie"]!!.jsonObject["title"]!!.toString().trim('"'))
        assertEquals("12.35", body["progress"].toString())

        server.enqueue(reply(201, "{}"))
        client.scrobble("stop", MediaRef(false, "Breaking Bad", season = 1, episode = 2), 95.0)
        val episode = kotlinx.serialization.json.Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("2", episode["episode"]!!.jsonObject["number"].toString())
        assertNull(episode["movie"])

        server.enqueue(reply(409)) // already scrobbled recently: not an error
        client.scrobble("start", MediaRef(true, "Inception", 2010), 1.0)
    }

    @Test fun titlesLoseProviderTagsAndMatchLoosely() {
        assertEquals("Breaking Bad" to 2008, TraktTitle.clean("EN - Breaking Bad (2008)"))
        assertEquals("Beach Movie" to 2021, TraktTitle.clean("|EN| Beach Movie [2021]"))
        assertEquals("Lost" to null, TraktTitle.clean("UK | Lost"))
        assertEquals(TraktTitle.key("Breaking Bad"), TraktTitle.key("breaking-bad"))
    }

    @Test fun watchedCacheMatchesMoviesByTitleAndYearAndShowsByEpisode() {
        val watched = TraktWatched()
        watched.replace(listOf(WatchedMovie("Inception", 2010), WatchedMovie("Beach Movie", 2021)),
            listOf(WatchedShow("Breaking Bad", 2008, setOf("1:1", "1:2"))), 5)
        assertTrue(watched.movieWatched("EN - Inception (2010)"))
        assertFalse(watched.movieWatched("EN - Inception (1999)"))      // another film with the same title
        assertTrue(watched.movieWatched("Beach Movie"))                   // no year on the provider side: any year
        assertTrue(watched.episodeWatched("EN - Breaking Bad (2008)", 1, 2))
        assertFalse(watched.episodeWatched("Breaking Bad", 1, 3))
        watched.mark(MediaRef(false, "Breaking Bad", season = 1, episode = 3))
        assertTrue(watched.episodeWatched("Breaking Bad", 1, 3))
        val again = TraktWatched.fromJson(watched.toJson())
        assertTrue(again.movieWatched("Inception (2010)")); assertEquals(5L, again.fetched)
        assertNotNull(again.shows["breakingbad"])
    }

    @Test fun overlayAddsTraktTicksButLocalEntriesWin() {
        val watched = TraktWatched(); watched.replace(listOf(WatchedMovie("Inception", 2010)), emptyList(), 1)
        val items = listOf(MediaItem("1", "Inception (2010)", "", "c"), MediaItem("2", "Other", "", "c"))
        val local = mapOf("2" to WatchState("movie:2", "Other", 10, 100, false, 1))
        val merged = overlayMovies(items, local, watched)
        assertTrue(merged["1"]!!.watched)
        assertEquals(10L, merged["2"]!!.positionMs)
        assertEquals(local, overlayMovies(items, local, TraktWatched()))
    }
}
