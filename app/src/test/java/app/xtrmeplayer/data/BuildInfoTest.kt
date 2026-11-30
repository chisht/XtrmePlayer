package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BuildInfoTest {
    @Test fun describesTheVersionEvenWithoutSigningInformation() {
        val context: Context = ApplicationProvider.getApplicationContext()
        assertTrue(BuildInfo.describe(context).startsWith("Version "))
    }

    @Test fun fingerprintIsTheLeadingBytesOfTheSha256InKeytoolFormat() {
        // SHA-256 of the empty input is e3b0c442 98fc1c14 ...
        assertEquals("E3:B0:C4:42:98:FC:1C:14", BuildInfo.fingerprint(ByteArray(0)))
    }
}
