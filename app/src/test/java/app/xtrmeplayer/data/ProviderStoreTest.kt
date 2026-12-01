package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProviderStoreTest {
    private lateinit var context: Context
    private lateinit var store: CredentialStore
    private val a = Credentials("http://a.example", "ua", "pa")
    private val b = Credentials("http://b.example", "ub", "pb")

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        store = CredentialStore(context)
        store.all().forEach { store.remove(it.id) }
        context.getSharedPreferences("provider_state", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun theFirstLoginBecomesProviderOneAndKeepsTheOriginalDatabase() {
        store.save(a)
        assertEquals(listOf("1"), store.all().map { it.id })
        assertEquals("Provider 1", store.active()?.name)
        assertEquals(a.server, store.load().server)
        assertEquals("player.db", PlayerDb.get(context).fileName)
    }

    @Test fun savingAgainChangesTheActiveProviderInsteadOfAddingOne() {
        store.save(a)
        store.save(a.copy(password = "new"))
        assertEquals(1, store.all().size)
        assertEquals("new", store.load().password)
    }

    @Test fun eachProviderHasItsOwnDatabaseAndItsOwnSettings() {
        store.save(a)
        val prefs = AppPrefs(context)
        prefs.lastGroupId = "news"
        val second = store.add("Second", b)
        assertEquals("Second", second.name)
        assertEquals("player.db", PlayerDb.get(context).fileName) // adding does not switch
        store.setActive(second.id)
        assertEquals("player_2.db", PlayerDb.get(context).fileName)
        assertEquals(b.server, store.load().server)
        assertEquals("", AppPrefs(context).lastGroupId) // the other provider's last group does not leak across
        AppPrefs(context).lastGroupId = "sports"
        store.setActive("1")
        assertEquals("news", AppPrefs(context).lastGroupId)
        assertNotEquals(PlayerDb.get(context).fileName, "player_2.db")
    }

    @Test fun removingTheActiveProviderFallsBackToAnotherOne() {
        store.save(a)
        val second = store.add("", b)
        assertTrue(second.name.startsWith("Provider")) // a blank name gets a default
        store.setActive(second.id)
        val rest = store.remove(second.id)
        assertEquals(listOf("1"), rest.map { it.id })
        assertEquals("1", ProviderState.activeId(context))
        assertEquals(a.server, store.load().server)
    }

    @Test fun renameKeepsTheLogin() {
        store.save(a)
        store.rename("1", "Home")
        assertEquals("Home", store.active()?.name)
        assertEquals(a.username, store.load().username)
    }
}
