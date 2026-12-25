package app.xtrmeplayer.ui

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/**
 * Typing a channel number on the remote: digits collect for a moment, then the channel is tuned.
 * A lone 0 is channel recall (back to the previous channel). As many digits as the longest channel number has tune at once.
 */
class NumberEntry(
    private val schedule: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val onShow: (String) -> Unit,
    private val onCommit: (Int) -> Unit,
    private val onRecall: () -> Unit,
    private val waitMs: Long = 1500,
    private val maxDigits: () -> Int = { MAX_DIGITS },
) {
    private val buffer = StringBuilder()
    private val commit = Runnable { finish() }

    fun digit(d: Int) {
        if (buffer.isEmpty() && d == 0) { onRecall(); return }
        buffer.append(d)
        cancel(commit)
        if (buffer.length >= maxDigits()) finish() else { onShow(buffer.toString()); schedule(commit, waitMs) }
    }

    /** Tune now (also called when the timeout runs out). */
    fun finish() {
        cancel(commit)
        if (buffer.isEmpty()) return
        val number = buffer.toString().toInt()
        buffer.setLength(0)
        onCommit(number)
    }

    companion object {
        const val MAX_DIGITS = 4

        /** Four, or more when the lineup has longer numbers. */
        fun digitsFor(channels: List<app.xtrmeplayer.data.Channel>) = maxOf(MAX_DIGITS, (channels.maxOfOrNull { it.number } ?: 0).toString().length).coerceAtMost(9)

        /** 0-9 for the number row and the keypad, or -1 for any other key. */
        fun digitOf(keyCode: Int): Int = when (keyCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
            else -> -1
        }

        fun onMainThread(onShow: (String) -> Unit, onCommit: (Int) -> Unit, onRecall: () -> Unit, maxDigits: () -> Int = { MAX_DIGITS }): NumberEntry {
            val handler = Handler(Looper.getMainLooper())
            return NumberEntry({ r, ms -> handler.postDelayed(r, ms) }, { handler.removeCallbacks(it) }, onShow, onCommit, onRecall, maxDigits = maxDigits)
        }
    }
}
