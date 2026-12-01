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

