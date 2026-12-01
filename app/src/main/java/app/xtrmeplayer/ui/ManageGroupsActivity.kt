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
import app.xtrmeplayer.data.Category
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.databinding.ActivityManageGroupsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Tick several groups and hide or show them in one go. Live TV, Movies and Series each keep their own list. */
class ManageGroupsActivity : AppCompatActivity() {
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
        for (b in listOf(binding.kindButton, binding.hideSelected, binding.showSelected, binding.clearSelection, binding.showChannels, binding.close)) b.scaleOnFocus(1.05f)
        binding.kindButton.setOnClickListener { kindIndex = (kindIndex + 1) % kinds.size; ticked.clear(); load() }
        binding.hideSelected.setOnClickListener { apply(hide = true) }
        binding.showSelected.setOnClickListener { apply(hide = false) }
        binding.clearSelection.setOnClickListener { ticked.clear(); adapter.notifyDataSetChanged() }
        binding.showChannels.setOnClickListener {
            prefs.hiddenChannels = emptySet()
            refreshChannelsButton()
            Toast.makeText(this, "Hidden channels are showing again", Toast.LENGTH_SHORT).show()
        }
        binding.close.setOnClickListener { finish() }
        load()
    }

    private fun load() {
        binding.kindButton.text = "${kinds[kindIndex].second}  ▸"
        refreshChannelsButton()
        lifecycleScope.launch {
            val groups = withContext(Dispatchers.IO) { db.categories(kinds[kindIndex].first) }
            adapter.submit(groups)
            if (groups.isEmpty()) binding.hint.text = "No groups here yet. Press Refresh on the home screen first."
        }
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
        prefs.hiddenGroups = if (hide) prefs.hiddenGroups + keys else prefs.hiddenGroups - keys.toSet()
        Toast.makeText(this, "${ticked.size} groups ${if (hide) "hidden" else "showing again"}", Toast.LENGTH_SHORT).show()
        ticked.clear()
        adapter.notifyDataSetChanged()
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        private var items = listOf<Category>()
        fun submit(list: List<Category>) { items = list; notifyDataSetChanged() }
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val box = CheckBox(parent.context).apply {
                layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 6 }
                minHeight = (44 * resources.displayMetrics.density).toInt()
                setPadding(24, 10, 24, 10)
                setBackgroundResource(R.drawable.card_background)
                setTextColor(resources.getColor(R.color.text_primary, null))
                textSize = 14f
                isFocusable = true
                scaleOnFocus(1.02f)
            }
            return Holder(box)
        }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val hidden = key(item.id) in prefs.hiddenGroups
            holder.box.setOnCheckedChangeListener(null)
            holder.box.text = item.name + if (hidden) "   (hidden)" else ""
            holder.box.alpha = if (hidden) 0.6f else 1f
            holder.box.isChecked = item.id in ticked
            holder.box.setOnCheckedChangeListener { _, checked -> if (checked) ticked += item.id else ticked -= item.id }
        }
        inner class Holder(val box: CheckBox) : RecyclerView.ViewHolder(box)
    }
}
