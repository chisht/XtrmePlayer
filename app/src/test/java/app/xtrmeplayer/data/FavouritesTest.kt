package app.xtrmeplayer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FavouritesTest {
    private lateinit var context: Context
    private lateinit var db: PlayerDb

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext(); PlayerDb.delete(context, "player.db"); db = PlayerDb.get(context)
        db.replaceCatalogue(
            listOf(Category("1", "News", 0), Category("2", "Sport", 1)), emptyList(), emptyList(),
            listOf(Channel("10", 1, "News One", "", "", "1", 0), Channel("11", 2, "Sport One", "", "", "2", 1), Channel("12", 3, "News Two", "", "", "1", 2)),
            emptyList(), emptyList(),
        )
        // The database is shared between tests in a run, and a catalogue refresh never touches favourites: start clean.
        db.writableDatabase.execSQL("DELETE FROM favourites")
    }
    @After fun tearDown() { db.close(); PlayerDb.delete(context, "player.db") }

    @Test fun theFavouritesGroupListsFavouritesFromEveryCategory() {
        db.toggleFavourite("10"); db.toggleFavourite("11")
        // The app asks for group id "fav" with favouritesOnly: it must not be treated as a provider category.
        assertEquals(listOf("10", "11"), db.channels("fav", favouritesOnly = true).map { it.id })
        assertEquals(listOf("11"), db.channels("2", favouritesOnly = false).map { it.id })
        assertEquals(listOf("10", "12"), db.channels("1").map { it.id })
        assertEquals(true, db.channels("*").first { it.id == "10" }.favourite)
    }

    @Test fun removingAFavouriteTakesItOutOfTheGroup() {
        assertEquals("nothing should be a favourite to start with", emptyList<String>(), db.channels("fav", favouritesOnly = true).map { it.id })
        assertEquals("first press adds it", true, db.toggleFavourite("10"))
        assertEquals(listOf("10"), db.channels("fav", favouritesOnly = true).map { it.id })
        assertEquals("second press removes it", false, db.toggleFavourite("10"))
        assertEquals(emptyList<String>(), db.channels("fav", favouritesOnly = true).map { it.id })
    }
}
