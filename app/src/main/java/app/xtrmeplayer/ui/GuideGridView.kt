package app.xtrmeplayer.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.OverScroller
import androidx.core.content.ContextCompat
import app.xtrmeplayer.R
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.Programme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The classic TV grid: channel names down the left, time across the top, one block per programme.
 * Drawn by hand because a normal list cannot keep the channel column fixed while the time axis scrolls.
 * Only the rows on screen are loaded, and only when they first appear.
 */
class GuideGridView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    interface Listener {
        fun onSelectionChanged(channel: Channel, programme: Programme?)
        fun onActivate(channel: Channel, programme: Programme?)
        /** OK was held, or Menu pressed, on this block. */
        fun onOptions(channel: Channel, programme: Programme?)
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val channelColumn = dp(150f)
    private val rowHeight = dp(46f)
    private val axisHeight = dp(28f)
    private val pxPerMinute = dp(3.6f)
    private val slotMs = 30 * 60_000L

    private val colours = Colours(
        background = context.themeColor(R.attr.xpBackground),
        block = context.themeColor(R.attr.xpProgramme),
        current = context.themeColor(R.attr.xpCurrentProgramme),
        focus = context.themeColor(R.attr.xpSurfaceFocus),
        accent = context.themeColor(R.attr.xpAccent),
        text = context.themeColor(R.attr.xpTextPrimary),
        muted = context.themeColor(R.attr.xpTextMuted),
        secondary = context.themeColor(R.attr.xpTextSecondary),
        divider = context.themeColor(R.attr.xpDivider),
    )
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(2.5f) }
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(12f) }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(11f) }
    private val rect = RectF()

    private var scope: CoroutineScope? = null
    private var loader: (suspend (Channel, Long, Long) -> List<Programme>)? = null
    private var listener: Listener? = null

    private var channels = listOf<Channel>()
    private val programmes = HashMap<String, List<Programme>>()
    private val loading = HashSet<String>()
    private var windowFrom = 0L
    private var windowTo = 0L

    private var firstRow = 0
    private var timeStart = 0L
    private var selRow = 0
    private var selIndex = -1      // index into the selected row's programmes; -1 = the "no information" block
    private var selTime = 0L       // keeps the time position steady while moving between channels

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun bind(scope: CoroutineScope, listener: Listener, loader: suspend (Channel, Long, Long) -> List<Programme>) {
        this.scope = scope
        this.listener = listener
        this.loader = loader
    }

    /** Whether a programme that already aired can be replayed from the provider's archive (drawn with a replay mark). */
    var replayable: (Channel, Programme) -> Boolean = { _, _ -> false }

    /** The channel to put the cursor on when the next list arrives (from "Show in guide"). */
    var pendingSelect: String? = null
    private var longPressed = false

    fun setChannels(list: List<Channel>) {
        channels = list
        dragged = false; rowOffset = 0f
        scroller.forceFinished(true)
        programmes.clear()
        loading.clear()
        val now = System.currentTimeMillis()
        windowFrom = now - 3 * 60 * 60_000L
        windowTo = now + 30 * 60 * 60_000L
        timeStart = (now / slotMs) * slotMs - slotMs
        selRow = 0
        selIndex = -1
        pendingSelect?.let { id -> selRow = channels.indexOfFirst { it.id == id }.coerceAtLeast(0); pendingSelect = null }
        selTime = now
        firstRow = 0
        ensureVisible()
        loadVisibleRows()
        reselect()
        invalidate()
    }

    private fun visibleRows(): Int = ((height - axisHeight) / rowHeight).toInt().coerceAtLeast(1)
    private var drewMarquee = false
    private var marqueeId = ""
    private var marqueeFraction = 0f
    private var marqueeAnim: android.animation.ValueAnimator? = null
    private var marqueeTop = 0f
    private var marqueeBottom = 0f

    private fun drawScrollingName(canvas: Canvas, channel: Channel, top: Float, bottom: Float, full: Float, room: Float) {
        drewMarquee = true
        marqueeTop = top; marqueeBottom = bottom
        if (marqueeId != channel.id) { stopMarquee(); marqueeId = channel.id }
        if (marqueeAnim == null) {
            marqueeAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = (((full - room) * 25).toLong() + 1500L).coerceAtLeast(2500L)
                startDelay = 700
                repeatCount = android.animation.ValueAnimator.INFINITE
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { marqueeFraction = it.animatedFraction; invalidate(0, marqueeTop.toInt(), channelColumn.toInt(), marqueeBottom.toInt() + 2) }
                start()
            }
        }
        // First 70% of each cycle scrolls to the end of the name; the rest holds, then it jumps back.
        val offset = minOf(marqueeFraction / 0.7f, 1f) * (full - room)
        canvas.save()
        canvas.clipRect(dp(40f), top, channelColumn - dp(6f), bottom)
        canvas.drawText(channel.name, dp(40f) - offset, top + rowHeight / 2 + dp(4f), label)
        canvas.restore()
    }

    private fun stopMarquee() {
        marqueeAnim?.cancel()
        marqueeAnim = null
        marqueeId = ""
        marqueeFraction = 0f
    }

    override fun onDetachedFromWindow() {
        stopMarquee()
        super.onDetachedFromWindow()
    }

    private fun visibleMs(): Long = ((width - channelColumn) / pxPerMinute * 60_000L).toLong()

    // ------------------------------------------------------------------ loading

    private fun loadVisibleRows() {
        val sc = scope ?: return
        val load = loader ?: return
        val last = (firstRow + visibleRows() + 1).coerceAtMost(channels.size - 1)
        for (row in firstRow..last) {
            val channel = channels.getOrNull(row) ?: continue
            if (programmes.containsKey(channel.id) || !loading.add(channel.id)) continue
            sc.launch {
                val list = try { load(channel, windowFrom, windowTo) } catch (_: Exception) { emptyList() }
                programmes[channel.id] = list
                loading.remove(channel.id)
                if (channels.getOrNull(selRow)?.id == channel.id) reselect()
                invalidate()
            }
        }
    }

    private fun row(index: Int): List<Programme> = channels.getOrNull(index)?.let { programmes[it.id] } ?: emptyList()

    private fun indexAt(list: List<Programme>, time: Long): Int {
        val inside = list.indexOfFirst { it.start <= time && time < it.stop }
        if (inside >= 0) return inside
        // A gap: take the next programme that starts after it, else the last one.
        val next = list.indexOfFirst { it.start > time }
        return if (next >= 0) next else list.lastIndex
    }

    /** Re-pick the selected block (after data arrived or the row changed) and tell the listener. */
    private fun reselect() {
        val channel = channels.getOrNull(selRow) ?: return
        val list = row(selRow)
        selIndex = if (list.isEmpty()) -1 else indexAt(list, selTime)
        listener?.onSelectionChanged(channel, list.getOrNull(selIndex))
        ensureVisible()
    }

    private fun ensureVisible() {
        if (dragged) return
        rowOffset = 0f
        val rows = visibleRows()
        if (selRow < firstRow) firstRow = selRow
        if (selRow >= firstRow + rows) firstRow = selRow - rows + 1
        val p = row(selRow).getOrNull(selIndex) ?: return
        val end = timeStart + visibleMs()
        if (p.start < timeStart) timeStart = (p.start / slotMs) * slotMs
        else if (p.start >= end - slotMs / 2) timeStart = (p.start / slotMs) * slotMs - slotMs
    }

    // ------------------------------------------------------------------ touch

    /** Pixels the first row is scrolled up by (a finger does not stop at row edges; keys do). */
    private var rowOffset = 0f
    /** The grid was dragged away from the cursor: data arriving must not pull it back. */
    private var dragged = false
    private val scroller = OverScroller(context)
    private var flingX = 0
    private var flingY = 0

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { scroller.forceFinished(true); return true }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (selectAt(e.x, e.y)) { performClick(); channels.getOrNull(selRow)?.let { listener?.onActivate(it, if (e.x < channelColumn) null else row(selRow).getOrNull(selIndex)) } }
            return true
        }
        override fun onLongPress(e: MotionEvent) { if (selectAt(e.x, e.y)) openOptions() }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean { pan(dx, dy); return true }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            // One direction at a time: a slightly slanted flick down the channels should not also run through the day.
            val across = kotlin.math.abs(vx) > kotlin.math.abs(vy)
            flingX = 0; flingY = 0
            scroller.fling(0, 0, if (across) -vx.toInt() else 0, if (across) 0 else -vy.toInt(), Int.MIN_VALUE, Int.MAX_VALUE, Int.MIN_VALUE, Int.MAX_VALUE)
            postInvalidateOnAnimation()
            return true
        }
    })

    @android.annotation.SuppressLint("ClickableViewAccessibility") // a tap calls performClick in onSingleTapUp
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) requestFocus()
        return gestures.onTouchEvent(event) || super.onTouchEvent(event)
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        pan((scroller.currX - flingX).toFloat(), (scroller.currY - flingY).toFloat())
        flingX = scroller.currX; flingY = scroller.currY
        postInvalidateOnAnimation()
    }

    private fun pan(dx: Float, dy: Float) {
        if (channels.isEmpty()) return
        dragged = true
        val lastTop = ((channels.size * rowHeight) - (height - axisHeight)).coerceAtLeast(0f)
        val top = (firstRow * rowHeight + rowOffset + dy).coerceIn(0f, lastTop)
        firstRow = (top / rowHeight).toInt()
        rowOffset = top - firstRow * rowHeight
        // As far back as anything on screen has programmes (catch-up channels reach back days), and to the end of the guide.
        val earliest = (firstRow..firstRow + visibleRows()).mapNotNull { row(it).firstOrNull()?.start }.minOrNull() ?: windowFrom
        timeStart = (timeStart + (dx / pxPerMinute * 60_000L).toLong()).coerceIn(minOf(earliest, timeStart, windowFrom), maxOf(windowTo - visibleMs(), timeStart.coerceAtMost(windowTo)))
        loadVisibleRows()
        invalidate()
    }

    /** Puts the cursor on what is under a finger. False on empty space. */
    private fun selectAt(x: Float, y: Float): Boolean {
        if (y < axisHeight) return false
        val touched = firstRow + ((y - axisHeight + rowOffset) / rowHeight).toInt()
        val channel = channels.getOrNull(touched) ?: return false
        selRow = touched
        selTime = if (x < channelColumn) System.currentTimeMillis() else timeStart + ((x - channelColumn) / pxPerMinute * 60_000L).toLong()
        val list = row(touched)
        selIndex = if (list.isEmpty()) -1 else indexAt(list, selTime)
        dragged = true // nothing moves under the finger
        listener?.onSelectionChanged(channel, list.getOrNull(selIndex))
        invalidate()
        return true
    }

    // ------------------------------------------------------------------ keys

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        scroller.forceFinished(true)
        dragged = false // back to the cursor
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> { moveAcross(1); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { moveAcross(-1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { moveDown(1); return true }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (selRow == 0) return false // let focus go up to the header buttons
                moveDown(-1); return true
            }
            // OK acts on release, so that holding it can open the context menu instead.
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.repeatCount == 0) { longPressed = false; event.startTracking() }
                return true
            }
        }
        // Page up and down are whatever keys are set in Remote keys.
        when (app.xtrmeplayer.data.KeyMapStore.get(context).resolve(app.xtrmeplayer.data.KeyContext.BROWSE, keyCode)) {
            app.xtrmeplayer.data.KeyAction.PAGE_DOWN -> { moveDown(visibleRows()); return true }
            app.xtrmeplayer.data.KeyAction.PAGE_UP -> { moveDown(-visibleRows()); return true }
            else -> {}
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            longPressed = true
            channels.getOrNull(selRow)?.let { listener?.onOptions(it, row(selRow).getOrNull(selIndex)) }
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (!longPressed && !event.isCanceled) channels.getOrNull(selRow)?.let { listener?.onActivate(it, row(selRow).getOrNull(selIndex)) }
                longPressed = false
                return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    /** Moves the cursor to a channel's row, on the programme that is on now (coming back from full screen on another channel). */
    fun selectChannel(channelId: String) {
        val row = channels.indexOfFirst { it.id == channelId }
        if (row < 0) return
        dragged = false
        selRow = row
        selTime = System.currentTimeMillis()
        ensureVisible()
        loadVisibleRows()
        reselect()
        invalidate()
    }

    /** Opens the context menu for the selected block (the Options key). */
    fun openOptions() {
        channels.getOrNull(selRow)?.let { listener?.onOptions(it, row(selRow).getOrNull(selIndex)) }
    }

    private fun moveAcross(step: Int) {
        val list = row(selRow)
        if (step < 0 && (list.isEmpty() || selIndex <= 0)) return // left is kept for catch-up (earlier programmes)
        if (list.isEmpty()) return
        val next = (selIndex + step).coerceIn(0, list.lastIndex)
        selIndex = next
        selTime = list[next].start
        listener?.onSelectionChanged(channels[selRow], list[next])
        ensureVisible()
        invalidate()
    }

    private fun moveDown(step: Int) {
        if (channels.isEmpty()) return
        selRow = (selRow + step).coerceIn(0, channels.lastIndex)
        ensureVisible()
        loadVisibleRows()
        reselect()
        invalidate()
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(colours.background)
        val now = System.currentTimeMillis()
        val gridRight = width.toFloat()
        val rows = visibleRows()
        loadVisibleRows()

        drewMarquee = false
        for (i in 0..rows + 1) {
            val index = firstRow + i
            val channel = channels.getOrNull(index) ?: break
            val top = axisHeight + i * rowHeight - rowOffset
            if (top > height) break
            val bottom = top + rowHeight - dp(2f)
            val selectedRow = index == selRow

            // programme blocks, clipped so one that began before the window never covers the channel column
            canvas.save()
            canvas.clipRect(channelColumn, top, gridRight, bottom)
            val list = programmes[channel.id]
            if (list == null || list.isEmpty()) {
                drawBlock(canvas, channelColumn, top, gridRight, bottom, if (list == null) "Loading…" else "No guide information",
                    current = false, selected = selectedRow && selIndex < 0, muted = true)
            } else {
                for ((n, p) in list.withIndex()) {
                    val x0 = channelColumn + (p.start - timeStart) / 60_000f * pxPerMinute
                    val x1 = channelColumn + (p.stop - timeStart) / 60_000f * pxPerMinute
                    if (x1 <= channelColumn || x0 >= gridRight) continue
                    val past = p.stop <= now
                    val replay = past && replayable(channel, p)
                    drawBlock(canvas, x0, top, x1, bottom, if (replay) "\u21BA ${p.title}" else p.title, current = p.start <= now && now < p.stop,
                        selected = selectedRow && n == selIndex, muted = past && !replay)
                }
            }
            canvas.restore()

            // channel column
            fill.color = if (selectedRow) colours.focus else colours.background
            canvas.drawRect(0f, top, channelColumn - dp(2f), bottom, fill)
            label.color = colours.muted
            canvas.drawText(if (channel.number > 0) channel.number.toString() else "", dp(8f), top + rowHeight / 2 + dp(4f), label)
            label.color = if (selectedRow) colours.text else colours.secondary
            val room = channelColumn - dp(56f)
            val full = label.measureText(channel.name)
            if (selectedRow && full > room) {
                // The selected channel's name is too long for the column: it scrolls (a pause at each end), like the lists.
                drawScrollingName(canvas, channel, top, bottom, full, room)
            } else {
                val name = TextUtils.ellipsize(channel.name, label, room, TextUtils.TruncateAt.END)
                canvas.drawText(name, 0, name.length, dp(40f), top + rowHeight / 2 + dp(4f), label)
            }
        }
        if (!drewMarquee) stopMarquee()

        // time axis, over the rows: one that is partly scrolled away ends below it
        fill.color = colours.background
        canvas.drawRect(0f, 0f, gridRight, axisHeight, fill)
        label.color = colours.secondary
        var t = Math.floorDiv(timeStart, slotMs) * slotMs
        while (true) {
            val x = channelColumn + (t - timeStart) / 60_000f * pxPerMinute
            if (x > gridRight) break
            if (x >= channelColumn) canvas.drawText(time(t), x + dp(4f), axisHeight - dp(8f), label)
            t += slotMs
        }

        // "now" line
        val nowX = channelColumn + (now - timeStart) / 60_000f * pxPerMinute
        if (nowX in channelColumn..gridRight) {
            fill.color = colours.accent
            canvas.drawRect(nowX - dp(1f), axisHeight, nowX + dp(1f), height.toFloat(), fill)
        }
    }

    private fun drawBlock(c: Canvas, x0: Float, top: Float, x1: Float, bottom: Float, title: String,
                          current: Boolean, selected: Boolean, muted: Boolean) {
        rect.set(x0 + dp(1f), top, x1 - dp(1f), bottom)
        fill.color = when {
            selected -> colours.focus
            current -> colours.current
            else -> colours.block
        }
        c.drawRoundRect(rect, dp(6f), dp(6f), fill)
        if (selected) {
            stroke.color = if (hasFocus()) colours.accent else colours.muted
            c.drawRoundRect(rect, dp(6f), dp(6f), stroke)
        }
        val visibleLeft = maxOf(rect.left, channelColumn) + dp(8f)
        val available = rect.right - visibleLeft - dp(6f)
        if (available <= dp(12f)) return
        small.color = if (muted) colours.muted else colours.text
        val shown = TextUtils.ellipsize(title, small, available, TextUtils.TruncateAt.END)
        c.drawText(shown, 0, shown.length, visibleLeft, top + rowHeight / 2 + dp(3f), small)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    private class Colours(
        val background: Int, val block: Int, val current: Int, val focus: Int, val accent: Int,
        val text: Int, val muted: Int, val secondary: Int, val divider: Int,
    )
}
