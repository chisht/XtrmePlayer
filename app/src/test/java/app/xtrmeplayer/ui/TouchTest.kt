package app.xtrmeplayer.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import app.xtrmeplayer.R
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.Programme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h360dp-land-mdpi")
class TouchTest {
    private val activated = mutableListOf<String>()
    private val held = mutableListOf<String>()
    private var selected = ""
    private lateinit var grid: GuideGridView
    private var clock = 1000L

    @Before fun setUp() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_XtrmePlayer)
        grid = GuideGridView(context)
        grid.bind(CoroutineScope(Dispatchers.Unconfined), object : GuideGridView.Listener {
            override fun onSelectionChanged(channel: Channel, programme: Programme?) { selected = channel.id }
            override fun onActivate(channel: Channel, programme: Programme?) { activated += "${channel.id}:${programme?.title}" }
            override fun onOptions(channel: Channel, programme: Programme?) { held += channel.id }
        }) { c, from, to -> generateSequence(from / 3_600_000 * 3_600_000) { it + 3_600_000 }.takeWhile { it < to }.map { Programme(c.id, it, it + 3_600_000, "P${it / 3_600_000}", "") }.toList() }
        grid.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
        grid.layout(0, 0, 800, 300)
        grid.setChannels((0 until 100).map { Channel("$it", it + 1, "Channel $it", "", "", "1", it) })
        draw()
    }

    private fun draw() = grid.draw(Canvas(Bitmap.createBitmap(800, 300, Bitmap.Config.ARGB_8888)))
    private fun touch(action: Int, x: Float, y: Float, down: Long) { MotionEvent.obtain(down, clock, action, x, y, 0).let { grid.dispatchTouchEvent(it); it.recycle() } }
    private fun tap(x: Float, y: Float) { val d = clock; touch(MotionEvent.ACTION_DOWN, x, y, d); clock += 50; touch(MotionEvent.ACTION_UP, x, y, d); clock += 1000; shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)) }
    private fun drag(x: Float, fromY: Float, toY: Float) {
        val d = clock
        touch(MotionEvent.ACTION_DOWN, x, fromY, d)
        for (i in 1..10) { clock += 100; touch(MotionEvent.ACTION_MOVE, x, fromY + (toY - fromY) * i / 10, d) }
        clock += 500; touch(MotionEvent.ACTION_MOVE, x, toY, d); clock += 500; touch(MotionEvent.ACTION_UP, x, toY, d); clock += 1000
    }

    @Test fun aTapSelectsAndOpensWhatIsUnderTheFinger() {
        tap(50f, 28f + 46f * 2 + 10f) // the third channel's name
        assertEquals("2", selected); assertEquals(listOf("2:null"), activated)
        tap(400f, 28f + 46f * 1 + 10f) // a programme of the second channel
        assertEquals("1", selected); assertTrue(activated.last(), activated.last().startsWith("1:P"))
        tap(400f, 10f) // the time axis does nothing
        assertEquals(2, activated.size)
    }

    @Test fun draggingScrollsTheChannelsWithoutOpeningAnything() {
        drag(400f, 280f, 50f)
        draw()
        assertTrue(activated.isEmpty())
        tap(50f, 28f + 5f)
        assertTrue("scrolled to $selected", selected.toInt() in 3..6)
        repeat(60) { drag(400f, 280f, 50f) }
        draw(); tap(50f, 290f)
        assertEquals("the end of the list", "99", selected)
    }

    @Test fun holdingOpensTheOptions() {
        touch(MotionEvent.ACTION_DOWN, 50f, 40f, clock)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(listOf("0"), held)
    }

    @Test fun screensOpen() {
        for (screen in listOf(SettingsActivity::class.java, HubActivity::class.java, ManageGroupsActivity::class.java)) {
            Robolectric.buildActivity(screen).use { it.setup(); shadowOf(Looper.getMainLooper()).idle() }
        }
    }
}
