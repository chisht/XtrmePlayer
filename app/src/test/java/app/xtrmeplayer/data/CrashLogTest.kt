package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashLogTest {
    private lateinit var context: Context

    @Before fun setUp() { context = ApplicationProvider.getApplicationContext(); CrashLog.clear(context) }

    @Test fun recordsAProblemWithItsStackTraceAndClears() {
        assertEquals("", CrashLog.read(context))
        CrashLog.note(context, "Update failed", IllegalStateException("boom"))
        val text = CrashLog.read(context)
        assertTrue(text, text.contains("Update failed") && text.contains("boom") && text.contains("IllegalStateException"))
        CrashLog.clear(context)
        assertEquals("", CrashLog.read(context))
    }

    @Test fun keepsOnlyTheNewestEntries() {
        repeat(400) { CrashLog.note(context, "entry $it") }
        val text = CrashLog.read(context)
        assertTrue(text.length <= 8000)
        assertTrue(text.contains("entry 399"))
        assertFalse(text.contains("entry 0\n"))
    }
}
