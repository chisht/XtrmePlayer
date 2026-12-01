package app.xtrmeplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BufferModeTest {
    @Test fun everyLevelObeysThePlayersRules() {
        // ExoPlayer refuses a load control where these do not hold.
        for (mode in BufferMode.values().filterNot { it.isDefault }) {
            assertTrue(mode.name, mode.startMs <= mode.minMs && mode.rebufferMs <= mode.minMs && mode.minMs <= mode.maxMs)
            assertTrue(mode.name, mode.maxBytes > 0)
        }
    }

    @Test fun largerLevelsBufferMoreAndCycleBackToNormal() {
        assertTrue(BufferMode.LARGE.maxMs > 0 && BufferMode.EXTRA.maxMs > BufferMode.LARGE.maxMs)
        assertEquals(BufferMode.LARGE, BufferMode.NORMAL.next())
        assertEquals(BufferMode.EXTRA, BufferMode.LARGE.next())
        assertEquals(BufferMode.NORMAL, BufferMode.EXTRA.next())
    }

    @Test fun unknownOrMissingNamesMeanNormal() {
        assertEquals(BufferMode.NORMAL, BufferMode.from(null))
        assertEquals(BufferMode.NORMAL, BufferMode.from("nonsense"))
        assertEquals(BufferMode.EXTRA, BufferMode.from("EXTRA"))
    }
}
