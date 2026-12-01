package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PreviewDelayTest {
    @Test fun defaultsToTwoSecondsAndStaysInRange() {
        val context: Context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = AppPrefs(context)
        assertEquals(2, prefs.previewDelaySeconds)
        prefs.previewDelaySeconds = 5
        assertEquals(5, prefs.previewDelaySeconds)
        prefs.previewDelaySeconds = 99
        assertEquals(15, prefs.previewDelaySeconds)
        prefs.previewDelaySeconds = 0
        assertEquals(1, prefs.previewDelaySeconds)
    }
}

class GuideAttemptsTest {
    @org.junit.Test fun startsWithWhatWorkedLastTime() {
        org.junit.Assert.assertEquals(listOf(false, true, true), GuideAttempts.http1Flags(false))
        org.junit.Assert.assertEquals(listOf(true, false, true), GuideAttempts.http1Flags(true))
    }
}
