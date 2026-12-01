package app.xtrmeplayer.data

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyMapTest {
    private val map = KeyMap.defaults()

    @Test fun defaultsPageWithChannelAndMediaKeysAndUseTheColours() {
        assertEquals(KeyAction.PAGE_DOWN, map.resolve(KeyContext.BROWSE, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        assertEquals(KeyAction.PAGE_UP, map.resolve(KeyContext.BROWSE, KeyEvent.KEYCODE_CHANNEL_UP))
        assertEquals(KeyAction.FAVOURITE, map.resolve(KeyContext.BROWSE, KeyEvent.KEYCODE_PROG_RED))
        assertEquals(KeyAction.OPTIONS, map.resolve(KeyContext.BROWSE, KeyEvent.KEYCODE_MENU))
        assertNull(map.resolve(KeyContext.BROWSE, KeyEvent.KEYCODE_DPAD_UP))
    }

    @Test fun goToMenuStartsUnassigned() {
        assertTrue(map.keysFor(KeyAction.FOCUS_MENU).isEmpty())
        val assigned = map.add(KeyAction.FOCUS_MENU, KeyEvent.KEYCODE_PROG_BLUE)
        assertEquals(KeyAction.FOCUS_MENU, assigned.resolve(KeyContext.BROWSE, KeyEvent.KEYCODE_PROG_BLUE))
        assertTrue(assigned.keysFor(KeyAction.OPTIONS).contains(KeyEvent.KEYCODE_MENU))
    }

    @Test fun theSameKeyCanMeanDifferentThingsInEachContext() {
        assertEquals(KeyAction.PAGE_UP, map.resolve(KeyContext.BROWSE, KeyEvent.KEYCODE_CHANNEL_UP))
        assertEquals(KeyAction.CHANNEL_UP, map.resolve(KeyContext.PLAYER, KeyEvent.KEYCODE_CHANNEL_UP))
        assertEquals(KeyAction.GROUP_LIST, map.resolve(KeyContext.BROWSE, KeyEvent.KEYCODE_PROG_GREEN))
        assertEquals(KeyAction.PLAYER_RECALL, map.resolve(KeyContext.PLAYER, KeyEvent.KEYCODE_PROG_GREEN))
        // Fast-forward pages a list while browsing but is not used by the player map (it seeks movies).
        assertNull(map.resolve(KeyContext.PLAYER, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
    }

    @Test fun givingAKeyToAnActionTakesItFromTheOneThatHadIt() {
        assertEquals(KeyAction.FAVOURITE, map.conflict(KeyAction.NEXT_GROUP, KeyEvent.KEYCODE_PROG_RED))
        val next = map.add(KeyAction.NEXT_GROUP, KeyEvent.KEYCODE_PROG_RED)
        assertEquals(KeyAction.NEXT_GROUP, next.resolve(KeyContext.BROWSE, KeyEvent.KEYCODE_PROG_RED))
        assertTrue(next.keysFor(KeyAction.FAVOURITE).isEmpty())
        // The player map was not touched.
        assertEquals(KeyAction.PLAYER_FAVOURITE, next.resolve(KeyContext.PLAYER, KeyEvent.KEYCODE_PROG_RED))
    }

    @Test fun reservedKeysCannotBeAssigned() {
        for (key in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_7)) {
            assertTrue(KeyMap.isReserved(key))
            assertNull(map.add(KeyAction.OPTIONS, key).resolve(KeyContext.BROWSE, key))
        }
        assertFalse(KeyMap.isReserved(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
    }

    @Test fun removeClearAndResetWork() {
        val removed = map.remove(KeyAction.OPTIONS, KeyEvent.KEYCODE_MENU)
        assertNull(removed.resolve(KeyContext.BROWSE, KeyEvent.KEYCODE_MENU))
        assertEquals(KeyAction.OPTIONS, removed.resolve(KeyContext.BROWSE, KeyEvent.KEYCODE_PROG_BLUE))
        assertTrue(removed.clear(KeyAction.OPTIONS).keysFor(KeyAction.OPTIONS).isEmpty())
        assertEquals(map.keysFor(KeyAction.OPTIONS), removed.clear(KeyAction.OPTIONS).reset(KeyAction.OPTIONS).keysFor(KeyAction.OPTIONS))
    }

    @Test fun savesAndLoadsAndFallsBackToDefaultsForAnythingMissingOrBroken() {
        val edited = map.clear(KeyAction.PAGE_UP).add(KeyAction.PAGE_UP, KeyEvent.KEYCODE_MEDIA_REWIND)
        val loaded = KeyMap.fromJson(edited.toJson())
        assertEquals(setOf(KeyEvent.KEYCODE_MEDIA_REWIND), loaded.keysFor(KeyAction.PAGE_UP))
        assertEquals(map.keysFor(KeyAction.FAVOURITE), KeyMap.fromJson("""{"PAGE_UP":[89]}""").keysFor(KeyAction.FAVOURITE))
        assertEquals(map.keysFor(KeyAction.PAGE_DOWN), KeyMap.fromJson("not json").keysFor(KeyAction.PAGE_DOWN))
        assertEquals(map.keysFor(KeyAction.PAGE_DOWN), KeyMap.fromJson(null).keysFor(KeyAction.PAGE_DOWN))
        // A saved reserved key is ignored on load.
        assertTrue(KeyMap.fromJson("""{"OPTIONS":[${KeyEvent.KEYCODE_BACK}]}""").keysFor(KeyAction.OPTIONS).isEmpty())
    }
}
