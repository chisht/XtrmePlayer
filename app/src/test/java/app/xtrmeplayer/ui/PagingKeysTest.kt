package app.xtrmeplayer.ui

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class PagingKeysTest {
    @Test fun channelAndMediaKeysPageLikePageUpAndDown() {
        for (k in listOf(KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS)) assertEquals(-1, pagingDirection(k))
        for (k in listOf(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT)) assertEquals(1, pagingDirection(k))
        for (k in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_BACK)) assertEquals(0, pagingDirection(k))
    }
}
