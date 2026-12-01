package app.xtrmeplayer.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.Catchup
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.data.SearchIndex
import app.xtrmeplayer.databinding.ActivitySearchBinding
import app.xtrmeplayer.databinding.RowHeaderBinding
import app.xtrmeplayer.databinding.RowResultBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Two searches, as in the Kodi add-on: one across channels, movies and series, and one for programme titles in the
 * TV guide ("On now" and "Coming up"). Earlier searches are kept for each.
 */
class SearchActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySearchBinding
    private val db by lazy { PlayerDb.get(this) }
    private val prefs by lazy { AppPrefs(this) }
    private val adapter = ResultAdapter()
    private var guideMode = false
    private var job: Job? = null
    private var index: SearchIndex? = null

    private val kind get() = if (guideMode) "guide" else "all"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySearchBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.results.layoutManager = LinearLayoutManager(this)
        binding.results.adapter = adapter
        binding.close.setOnClickListener { finish() }
        onBackPressedDispatcher.addCallback(this, closeSection)
        for (pill in listOf(binding.searchAll, binding.searchGuide)) pill.scaleOnFocus(1.06f)
        binding.close.scaleOnFocus(1.05f)
        binding.searchAll.setOnClickListener { setMode(false) }
        binding.searchGuide.setOnClickListener { setMode(true) }
        binding.query.doAfterTextChanged { schedule() }
        binding.query.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) {
                remember()
                (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(binding.query.windowToken, 0)
                true
            } else false
        }
        val preset = intent.getStringExtra(EXTRA_QUERY)
        setMode(intent.getBooleanExtra(EXTRA_GUIDE, false))
        // Opened from a context menu: search straight away and land on the results, not the keyboard.
        if (preset.isNullOrBlank()) binding.query.requestFocus()
        else { binding.query.setText(preset); binding.results.requestFocus() }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        // Page up and down (whatever keys are set in Remote keys) move through the results.
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            val key = app.xtrmeplayer.data.KeyMapStore.get(this).resolve(app.xtrmeplayer.data.KeyContext.BROWSE, event.keyCode)
            if (key == app.xtrmeplayer.data.KeyAction.PAGE_UP || key == app.xtrmeplayer.data.KeyAction.PAGE_DOWN) {
                if (pageList(binding.results, if (key == app.xtrmeplayer.data.KeyAction.PAGE_UP) -1 else 1) != null) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun setMode(guide: Boolean) {
        guideMode = guide
        binding.searchAll.isSelected = !guide
        binding.searchGuide.isSelected = guide
        binding.query.hint = if (guide) "Part of a programme title, for example news" else "Part of a channel, movie or series name"
        search()
    }

    private fun schedule() {
        job?.cancel()
        // Say so at once, not after the short pause that waits for typing to settle.
        val typed = binding.query.text.toString().trim()
        if (typed.length >= 2) showSearching(typed)
        job = lifecycleScope.launch { delay(350); search() }
    }

    private fun showSearching(q: String) {
        binding.searchProgress.visibility = android.view.View.VISIBLE
        binding.searchStatus.text = "Searching for \"$q\"\u2026"
    }

    private fun remember() { prefs.addSearch(kind, binding.query.text.toString()) }

    private fun search() {
        val q = binding.query.text.toString().trim()
        if (q.length < 2) { showHistory(); return }
        job?.cancel()
        showSearching(q)
        job = lifecycleScope.launch {
            val count: Int
            if (guideMode) {
                guideSections = withContext(Dispatchers.IO) { searchGuide(q) }
                openSection = null
                renderGuide()
                count = guideSections.sumOf { it.second.size }
            } else {
                val rows = withContext(Dispatchers.IO) { searchLibrary(q) }
                closeSection.isEnabled = false
                adapter.rows = rows
                count = rows.count { it is Row.Item }
            }
            binding.searchProgress.visibility = android.view.View.INVISIBLE
            binding.searchStatus.text = if (count == 0) "Nothing found for \"$q\"" + (if (guideMode) guideRange() else "") else "$count results"
        }
    }

    // Guide search shows a small menu first (Catch-up, On now, Future, with counts); choosing one opens its list.
    private var guideSections: List<Pair<String, List<Row.Item>>> = emptyList()
    private var openSection: Int? = null
    private val closeSection = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { openSection = null; renderGuide(); focusFirstResult() }
    }

    private fun renderGuide() {
        val open = openSection
        closeSection.isEnabled = open != null
        adapter.rows = if (open == null) {
            guideSections.mapIndexed { index, (title, items) ->
                Row.Item("$title (${items.size})", "Select to see the list") { openSection = index; renderGuide(); focusFirstResult() }
            }
        } else listOf<Row>(Row.Header("${guideSections[open].first} (${guideSections[open].second.size})  \u00B7  Back returns to the menu")) + guideSections[open].second
    }

    private fun focusFirstResult() {
        binding.results.post { binding.results.findViewHolderForAdapterPosition(if (openSection == null) 0 else 1)?.itemView?.requestFocus() }
    }

    private fun showHistory() {
        closeSection.isEnabled = false
        binding.searchProgress.visibility = android.view.View.INVISIBLE
        val terms = prefs.searches(kind)
        val rows = mutableListOf<Row>()
        if (terms.isNotEmpty()) {
            rows += Row.Header("Recent searches")
            terms.forEach { term ->
                rows += Row.Item(term, "Select to search again  ·  hold to remove", onLongClick = { prefs.removeSearch(kind, term); showHistory() }) {
                    binding.query.setText(term); binding.query.setSelection(term.length)
                }
            }
            rows += Row.Item("Clear search history", "") { prefs.clearSearches(kind); showHistory() }
        }
        adapter.rows = rows
        binding.searchStatus.text = if (terms.isEmpty()) "Type at least two letters" else ""
    }

    private fun airedText(start: Long): String = SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault()).format(Date(start))

    private fun guideRange(): String {
        val count = db.programmeCount()
        return if (count == 0L) "  ·  the TV guide has not been downloaded yet" else ""
    }

    // ------------------------------------------------------------------ the two searches

    private fun searchLibrary(q: String): List<Row> {
        val hide = prefs.hideAdult
        val rows = mutableListOf<Row>()
        val channels = db.searchChannels(q, hide)
        if (channels.isNotEmpty()) rows += Row.Header("Channels (${channels.size})")
        channels.forEach { c ->
            rows += Row.Item((if (c.number > 0) "${c.number}  " else "") + c.name, "Live channel  ·  select to watch") {
                remember(); startActivity(PlayerActivity.channelIntent(this, c.id, "*", false))
            }
        }
        val movies = db.searchMedia("movies", q, hide)
        if (movies.isNotEmpty()) rows += Row.Header("Movies (${movies.size})")
        movies.forEach { m ->
            rows += Row.Item(m.name, listOf("Movie", m.rating.takeIf { it.isNotBlank() }?.let { "rated $it" }).filterNotNull().joinToString("  ·  ")) {
                remember(); startActivity(PlayerActivity.mediaIntent(this, m.id))
            }
        }
        val series = db.searchMedia("series", q, hide)
        if (series.isNotEmpty()) rows += Row.Header("Series (${series.size})")
        series.forEach { s ->
            rows += Row.Item(s.name, "Series  ·  select to see the episodes") {
                remember(); startActivity(SeriesActivity.intent(this, s.id, s.name))
            }
        }
        return rows
    }

    private fun searchGuide(q: String): List<Pair<String, List<Row.Item>>> {
        val hide = prefs.hideAdult
        val idx = index ?: SearchIndex(db, db.channels(hideAdult = hide)).also { index = it }
        val now = System.currentTimeMillis()
        val onNow = mutableListOf<Row.Item>()
        val upcoming = mutableListOf<Row.Item>()
        val replays = mutableListOf<Row.Item>()
        // Reach back far enough to find what already aired; only archive channels can replay it.
        for (p in db.programmesMatching(q, now - 7 * 24 * 3_600_000L, limit = 800)) {
            for (channel in idx.channelsFor(p.channelId).take(2)) {
                val label = (if (channel.number > 0) "${channel.number}  " else "") + channel.name
                if (p.stop <= now) {
                    if (Catchup.canReplay(channel, p, now)) {
                        replays += Row.Item(p.title, "$label  ·  aired ${airedText(p.start)}  ·  select to replay") {
                            remember(); playCatchup(channel, p) {}
                        }
                    }
                } else if (p.start <= now) {
                    onNow += Row.Item(p.title, "$label  ·  until ${time(p.stop)}") {
                        remember(); startActivity(PlayerActivity.channelIntent(this, channel.id, "*", false))
                    }
                } else {
                    upcoming += Row.Item(p.title, "$label  ·  ${whenText(p.start, now)}") {
                        Toast.makeText(this, "Starts ${whenText(p.start, now)} on ${channel.name}. Open the TV guide to see it in the grid.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        // Catch-up first (newest first: the one that aired last is the one most people want), then what is on now, then later.
        return buildList {
            if (replays.isNotEmpty()) add("Catch-up" to replays.asReversed())
            if (onNow.isNotEmpty()) add("On now" to onNow.toList())
            if (upcoming.isNotEmpty()) add("Future" to upcoming.toList())
        }
    }

    private fun whenText(start: Long, now: Long): String {
        val minutes = (start - now) / 60_000
        val day = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(start))
        return when {
            minutes < 60 -> "${time(start)}  (in $minutes min)"
            minutes < 24 * 60 -> "today ${time(start)}"
            else -> "$day ${time(start)}"
        }
    }

    // ------------------------------------------------------------------ list

    sealed interface Row {
        data class Header(val text: String) : Row
        class Item(val title: String, val subtitle: String, val onLongClick: (() -> Unit)? = null, val onClick: () -> Unit) : Row
    }

    private inner class ResultAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var rows: List<Row> = emptyList()
            set(value) { field = value; notifyDataSetChanged() }

        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) object : RecyclerView.ViewHolder(RowHeaderBinding.inflate(inflater, parent, false).root) {}
            else object : RecyclerView.ViewHolder(RowResultBinding.inflate(inflater, parent, false).root.also { it.scaleOnFocus(1.02f) }) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> (holder.itemView as TextView).text = row.text
                is Row.Item -> {
                    val b = RowResultBinding.bind(holder.itemView)
                    b.resultTitle.text = row.title
                    b.resultSub.text = row.subtitle
                    b.resultSub.visibility = if (row.subtitle.isBlank()) android.view.View.GONE else android.view.View.VISIBLE
                    holder.itemView.setOnClickListener { row.onClick() }
                    holder.itemView.setOnLongClickListener { row.onLongClick?.let { it(); true } ?: false }
                }
            }
        }
    }

    companion object {
        private const val EXTRA_QUERY = "query"
        private const val EXTRA_GUIDE = "guide"
        fun intent(context: Context, query: String? = null, guide: Boolean = false) =
            Intent(context, SearchActivity::class.java).putExtra(EXTRA_QUERY, query).putExtra(EXTRA_GUIDE, guide)
    }
}
