package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UserAgentTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun theDefaultNamesTheAppItsVersionAndTheAndroidRelease() {
        val ua = UserAgent.default(context)
        assertTrue(ua, Regex("""XtrmePlayer/\d[\w.]* \(Android [\w.]+\)""").matches(ua))
    }

    @Test fun blankTheOldDefaultAndEarlierAutomaticValuesAreReplaced() {
        assertEquals(UserAgent.default(context), UserAgent.resolve(context, ""))
        assertEquals(UserAgent.default(context), UserAgent.resolve(context, Credentials.LEGACY_USER_AGENT))
        assertEquals(UserAgent.default(context), UserAgent.resolve(context, "XtrmePlayer/0.1.0 (Android 9)"))
    }

    @Test fun aValueTheUserChoseIsKept() {
        assertFalse(UserAgent.isAutomatic("MyPlayer/2.0"))
        assertEquals("MyPlayer/2.0", UserAgent.resolve(context, "MyPlayer/2.0"))
    }

    @Test fun aSavedProviderGetsTheCurrentDefault() {
        val store = CredentialStore(context)
        store.all().forEach { store.remove(it.id) }
        context.getSharedPreferences("provider_state", Context.MODE_PRIVATE).edit().clear().commit()
        store.save(Credentials("http://a.example", "u", "p", Credentials.LEGACY_USER_AGENT))
        assertEquals(UserAgent.default(context), store.load().userAgent)
    }
}
