package app.xtrmeplayer.ui

import android.view.View

/** Gentle zoom on focus so the selected card is obvious from across the room. */
fun View.scaleOnFocus(scale: Float = 1.035f, also: ((View, Boolean) -> Unit)? = null) {
    setOnFocusChangeListener { v, focused ->
        v.animate().scaleX(if (focused) scale else 1f).scaleY(if (focused) scale else 1f).setDuration(120).start()
        v.translationZ = if (focused) 8f else 0f
        also?.invoke(v, focused)
    }
}

/**
 * -1 or +1 for the keys that page a list while browsing, else 0. Android TV remotes often have no Page Up/Down, so
 * channel up/down and the media keys (rewind, fast-forward, previous, next) do it too.
 */
fun pagingDirection(keyCode: Int): Int = when (keyCode) {
    android.view.KeyEvent.KEYCODE_PAGE_UP, android.view.KeyEvent.KEYCODE_CHANNEL_UP, android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
    android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS, android.view.KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, android.view.KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> -1
    android.view.KeyEvent.KEYCODE_PAGE_DOWN, android.view.KeyEvent.KEYCODE_CHANNEL_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
    android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, android.view.KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> 1
    else -> 0
}
