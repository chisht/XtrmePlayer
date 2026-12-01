package app.xtrmeplayer.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.xtrmeplayer.R
import app.xtrmeplayer.data.KeyAction
import app.xtrmeplayer.data.KeyContext
import app.xtrmeplayer.data.KeyMap
import app.xtrmeplayer.data.KeyMapStore
import app.xtrmeplayer.databinding.ActivityKeysBinding

/** Settings > Remote keys: see what each action is set to, and change it by pressing the key you want. */
class KeysActivity : AppCompatActivity() {
    private lateinit var binding: ActivityKeysBinding
    private val adapter = Adapter()

    private sealed class Row {
        class Header(val title: String) : Row()
        class Entry(val action: KeyAction) : Row()
    }

    private val rows: List<Row> = KeyContext.values().flatMap { context ->
        listOf<Row>(Row.Header(context.title)) + KeyAction.values().filter { it.context == context }.map { Row.Entry(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityKeysBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        binding.resetAll.scaleOnFocus(1.05f); binding.close.scaleOnFocus(1.05f)
        binding.resetAll.setOnClickListener {
            AlertDialog.Builder(this).setTitle("Reset all keys?").setMessage("Every action goes back to its built-in keys.")
                .setPositiveButton("Reset") { _, _ -> save(KeyMap.defaults()) }.setNegativeButton("Cancel", null).show()
        }
        binding.close.setOnClickListener { finish() }
    }

    private fun map() = KeyMapStore.get(this)
    private fun save(map: KeyMap) { KeyMapStore.save(this, map); adapter.notifyDataSetChanged() }
    private fun keyName(code: Int) = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
    private fun describe(action: KeyAction): String =
        map().keysFor(action).sorted().joinToString(", ") { keyName(it) }.ifEmpty { "(no key)" }

    private fun editAction(action: KeyAction) {
        val keys = map().keysFor(action).sorted()
        val options = mutableListOf(Option("Add a key") { captureKey(action) })
        keys.forEach { key -> options += Option("Remove ${keyName(key)}") { save(map().remove(action, key)) } }
        if (keys.size > 1) options += Option("Remove all keys") { save(map().clear(action)) }
        options += Option("Reset to the built-in keys") { save(map().reset(action)) }
        showOptions(this, action.label, options, withSettings = false)
    }

    /** Waits for one key press. Back cancels; keys needed to move around cannot be used. */
    private fun captureKey(action: KeyAction) {
        val dialog = AlertDialog.Builder(this).setTitle(action.label)
            .setMessage("Press the key you want to use for this.\n\nBack cancels.").create()
        dialog.setOnKeyListener { d, keyCode, event ->
            when {
                keyCode == KeyEvent.KEYCODE_BACK -> false
                event.action != KeyEvent.ACTION_DOWN -> true
                KeyMap.isReserved(keyCode) -> {
                    dialog.setMessage("${keyName(keyCode)} can't be changed, it is needed to move around.\n\nPress another key, or Back to cancel.")
                    true
                }
                else -> { d.dismiss(); assign(action, keyCode); true }
            }
        }
        dialog.show()
    }

    private fun assign(action: KeyAction, keyCode: Int) {
        val map = map()
        if (keyCode in map.keysFor(action)) { Toast.makeText(this, "${keyName(keyCode)} already does that", Toast.LENGTH_SHORT).show(); return }
        val other = map.conflict(action, keyCode)
        if (other == null) { save(map.add(action, keyCode)); return }
        AlertDialog.Builder(this).setTitle("${keyName(keyCode)} is already used")
            .setMessage("It currently does: ${other.label}.\nUse it for ${action.label} instead?")
            .setPositiveButton("Replace") { _, _ -> save(map().add(action, keyCode)) }.setNegativeButton("Cancel", null).show()
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        inner class Holder(val text: TextView) : RecyclerView.ViewHolder(text)
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val density = resources.displayMetrics.density
            val view = TextView(parent.context).apply {
                layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                if (viewType == 0) {
                    setTextColor(resources.getColor(R.color.accent, null)); textSize = 15f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(0, (14 * density).toInt(), 0, (6 * density).toInt())
                } else {
                    (layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = (6 * density).toInt()
                    setBackgroundResource(R.drawable.card_background)
                    setTextColor(resources.getColor(R.color.text_primary, null)); textSize = 14f
                    minHeight = (44 * density).toInt()
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding((16 * density).toInt(), (8 * density).toInt(), (16 * density).toInt(), (8 * density).toInt())
                    isFocusable = true; isClickable = true
                    scaleOnFocus(1.02f)
                }
            }
            return Holder(view)
        }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> holder.text.text = row.title
                is Row.Entry -> {
                    holder.text.text = "${row.action.label}      ${describe(row.action)}"
                    holder.text.setOnClickListener { editAction(row.action) }
                }
            }
        }
    }
}
