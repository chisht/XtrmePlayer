package app.xtrmeplayer.ui

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveStreamTypeTest {
    @Test fun playlistChannelsThatAreHlsAreOpenedAsHls() {
        assertEquals(MimeTypes.APPLICATION_M3U8, PlayerFactory.liveMimeType("http://tv.example/live/news.m3u8?token=a.ts"))
        assertEquals(MimeTypes.APPLICATION_M3U8, PlayerFactory.liveMimeType("http://tv.example/live/NEWS.M3U8"))
        assertEquals(MimeTypes.VIDEO_MP2T, PlayerFactory.liveMimeType("http://tv.example/live/u/p/42.ts"))
        assertEquals(MimeTypes.VIDEO_MP2T, PlayerFactory.liveMimeType("http://tv.example/u/p/42?back=x.m3u8"))
    }
}
