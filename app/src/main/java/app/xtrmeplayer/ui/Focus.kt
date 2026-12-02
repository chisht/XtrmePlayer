package app.xtrmeplayer.ui

import android.view.View
import androidx.core.view.doOnNextLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Gentle zoom on focus so the selected card is obvious from across the room. */
/** True while an arrow key is held down: focus changes then skip their animation so scrolling keeps up. */
object FastKeys { @Volatile var held = false }

fun View.scaleOnFocus(scale: Float = 1.035f, also: ((View, Boolean) -> Unit)? = null) {
    setOnFocusChangeListener { v, focused ->
        if (FastKeys.held) { v.animate().cancel(); v.scaleX = if (focused) scale else 1f; v.scaleY = v.scaleX }
        else v.animate().scaleX(if (focused) scale else 1f).scaleY(if (focused) scale else 1f).setDuration(120).start()
        v.translationZ = if (focused) 8f else 0f
        also?.invoke(v, focused)
    }
}


/**
 * Moves the cursor a screenful up (-1) or down (+1) in a list and returns the position it went to, or null if it did not
 * apply. The cursor is put on the new row once the list has laid it out: asking before then finds no row, and the list
 * scrolled while the cursor stayed where it was.
 */
fun pageList(list: RecyclerView, direction: Int): Int? {
    val count = list.adapter?.itemCount ?: return null
    if (count == 0) return null
    val manager = list.layoutManager as? LinearLayoutManager ?: return null
    val shown = (manager.findLastVisibleItemPosition() - manager.findFirstVisibleItemPosition() + 1).coerceAtLeast(1)
    val current = list.focusedChild?.let { list.getChildAdapterPosition(it) }?.takeIf { it >= 0 }
        ?: manager.findFirstVisibleItemPosition().coerceAtLeast(0)
    val target = (current + direction * shown).coerceIn(0, count - 1)
    list.scrollToPosition(target)
    val focus = { list.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus() ?: false }
    if (!focus()) list.doOnNextLayout { focus() }
    return target
}
