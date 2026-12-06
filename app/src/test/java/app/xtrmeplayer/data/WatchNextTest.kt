package app.xtrmeplayer.data

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchNextTest {
    @Test fun aLinkCarriesTheProviderTheKindAndTheId() {
        val parts = WatchNext.parse(WatchNext.link("2", "series", "77", "Beach Show"))
        assertEquals(listOf("2", "series", "77", "Beach Show", ""), parts)
    }

    @Test fun aMovieLinkNeedsNoName() {
        assertEquals(listOf("1", "movie", "555", "", ""), WatchNext.parse(WatchNext.link("1", "movie", "555")))
    }

    @Test fun anEpisodeLinkCarriesItsSeries() {
        val parts = WatchNext.parse(WatchNext.link("1", "episode", "9001", "Beach Show", "77"))
        assertEquals(listOf("1", "episode", "9001", "Beach Show", "77"), parts)
    }

    @Test fun aChannelLinkIsUnderstood() {
        assertEquals(listOf("1", "channel", "5", "News", ""), WatchNext.parse(WatchNext.channelLink("1", "5", "News")))
    }

    @Test fun otherLinksAreIgnored() {
        assertNull(WatchNext.parse(Uri.parse("https://example.com/watch/1/movie/5")))
        assertNull(WatchNext.parse(Uri.parse("xtrmeplayer://watch/1/radio/5")))
        assertNull(WatchNext.parse(null))
    }
}
