package app.xtrmeplayer.ui

import android.os.Bundle
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.xtrmeplayer.R
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.GroupTicks
import app.xtrmeplayer.data.Category
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.databinding.ActivityManageGroupsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Tick several groups and hide or show them in one go. Live TV, Movies and Series each keep their own list. */
class ManageGroupsActivity : ThemedActivity() {
    private lateinit var binding: ActivityManageGroupsBinding
    private val prefs by lazy { AppPrefs(this) }
    private val db by lazy { PlayerDb.get(this) }
    private val kinds = listOf("live" to "Live TV", "vod" to "Movies", "series" to "Series")
    private var kindIndex = 0
    private val ticked = mutableSetOf<String>()
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityManageGroupsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        for (b in listOf(binding.tickMenu, binding.kindButton, binding.hideSelected, binding.showSelected, binding.revealHidden, binding.clearSelection, binding.showChannels, binding.close)) b.scaleOnFocus(1.05f)
        binding.kindButton.setOnClickListener { kindIndex = (kindIndex + 1) % kinds.size; ticked.clear(); load() }
        binding.tickMenu.setOnClickListener { openTickMenu() }
        binding.hideSelected.setOnClickListener { apply(hide = true) }
        binding.showSelected.setOnClickListener { apply(hide = false) }
        binding.revealHidden.setOnClickListener { chooseReveal(this, prefs) { refreshRevealButton() } }
        binding.clearSelection.setOnClickListener { ticked.clear(); adapter.notifyDataSetChanged() }
        binding.showChannels.setOnClickListener {
            prefs.hiddenChannels = emptySet()
            refreshChannelsButton()
            Toast.makeText(this, "Hidden channels are showing again", Toast.LENGTH_SHORT).show()
        }
        binding.close.setOnClickListener { finish() }
        load()
    }

    private fun refreshRevealButton() { binding.revealHidden.text = "Hidden groups: " + revealLabel(prefs) }

    // Channel up/down (or whatever is set as Page up/down in Remote keys) page through the groups.
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            val key = app.xtrmeplayer.data.KeyMapStore.get(this).resolve(app.xtrmeplayer.data.KeyContext.BROWSE, event.keyCode)
            if (key == app.xtrmeplayer.data.KeyAction.PAGE_UP || key == app.xtrmeplayer.data.KeyAction.PAGE_DOWN) {
                if (pageList(binding.list, if (key == app.xtrmeplayer.data.KeyAction.PAGE_UP) -1 else 1) != null) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun load() {
        refreshRevealButton()
        binding.kindButton.text = "${kinds[kindIndex].second}  ▸"
        refreshChannelsButton()
        lifecycleScope.launch {
            val groups = withContext(Dispatchers.IO) { db.categories(kinds[kindIndex].first) }
            adapter.submit(groups)
            if (groups.isEmpty()) binding.hint.text = "No groups here yet. Press Refresh on the home screen first."
        }
    }

    /** Tick many groups at once: by tag ("FR |", "UK |"), by alphabet, or by a word in the name. */
    private fun openTickMenu() {
        val groups = adapter.groups()
        if (groups.isEmpty()) return
        showOptions(this, "Tick groups", listOf(
            Option("By tag (FR, UK, AR ...)") { pickPrefixes(groups) },
            Option("Names in other alphabets (Arabic, Cyrillic, Asian ...)") {
                tick(groups.filter { GroupTicks.otherAlphabet(it.name) }, "in other alphabets")
            },
            Option("Names containing a word ...") { askWord(groups) },
            Option("All groups") { tick(groups, "") },
        ), withSettings = false)
    }

    private fun pickPrefixes(groups: List<Category>) {
        val found = GroupTicks.prefixes(groups.map { it.name })
        if (found.isEmpty()) { Toast.makeText(this, "No tags like \"FR |\" found in these group names", Toast.LENGTH_LONG).show(); return }
        val chosen = BooleanArray(found.size)
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Tick the groups with these tags")
            .setMultiChoiceItems(found.map { "${it.first}  (${it.second})" }.toTypedArray(), chosen) { _, which, checked -> chosen[which] = checked }
            .setPositiveButton("Tick them") { _, _ ->
                val tags = found.filterIndexed { i, _ -> chosen[i] }.map { it.first }.toSet()
                tick(groups.filter { GroupTicks.prefixOf(it.name) in tags }, "with those tags")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun askWord(groups: List<Category>) {
        val input = android.widget.EditText(this).apply { setSingleLine(); hint = "e.g. Arabic, XXX, Kids" }
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Tick groups whose name contains").setView(input)
            .setPositiveButton("Tick them") { _, _ ->
                val word = input.text.toString().trim()
                if (word.isNotEmpty()) tick(groups.filter { it.name.contains(word, ignoreCase = true) }, "containing \"$word\"")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun tick(matching: List<Category>, what: String) {
        ticked += matching.map { it.id }
        adapter.notifyDataSetChanged()
        Toast.makeText(this, if (matching.isEmpty()) "No groups $what" else "${matching.size} groups ticked. Now choose Hide selected.", Toast.LENGTH_LONG).show()
    }

    private fun refreshChannelsButton() {
        val n = prefs.hiddenChannels.size
        binding.showChannels.text = if (n == 0) "Show hidden channels" else "Show hidden channels ($n)"
        binding.showChannels.isEnabled = n > 0
    }

    private fun key(id: String) = prefs.groupKey(kinds[kindIndex].first, id)

    private fun apply(hide: Boolean) {
        if (ticked.isEmpty()) { Toast.makeText(this, "Tick one or more groups first", Toast.LENGTH_SHORT).show(); return }
        val keys = ticked.map(::key)
        prefs.storedHiddenGroups = if (hide) prefs.storedHiddenGroups + keys else prefs.storedHiddenGroups - keys.toSet()
        Toast.makeText(this, "${ticked.size} groups ${if (hide) "hidden" else "showing again"}", Toast.LENGTH_SHORT).show()
        ticked.clear()
        adapter.notifyDataSetChanged()
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        private var items = listOf<Category>()
        fun submit(list: List<Category>) { items = list; notifyDataSetChanged() }
        fun groups(): List<Category> = items
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val box = CheckBox(parent.context).apply {
                layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 6 }
                minHeight = (44 * resources.displayMetrics.density).toInt()
                setPadding(24, 10, 24, 10)
                setBackgroundResource(R.drawable.card_background)
                setTextColor(themeColor(R.attr.xpTextPrimary))
                textSize = 14f
                isFocusable = true
                scaleOnFocus(1.02f)
            }
            return Holder(box)
        }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val hidden = key(item.id) in prefs.storedHiddenGroups
            holder.box.setOnCheckedChangeListener(null)
            holder.box.text = item.name + if (hidden) "   (hidden)" else ""
            holder.box.alpha = if (hidden) 0.6f else 1f
            holder.box.isChecked = item.id in ticked
            holder.box.setOnCheckedChangeListener { _, checked -> if (checked) ticked += item.id else ticked -= item.id }
        }
        inner class Holder(val box: CheckBox) : RecyclerView.ViewHolder(box)
    }
}
