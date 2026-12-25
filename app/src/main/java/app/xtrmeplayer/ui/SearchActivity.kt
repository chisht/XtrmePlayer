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
class SearchActivity : ThemedActivity() {
    private lateinit var binding: ActivitySearchBinding
    private val db by lazy { PlayerDb.get(this) }
    private val prefs by lazy { AppPrefs(this) }
    private val adapter = ResultAdapter()
    private var guideMode = false
    private var job: Job? = null
    private lateinit var mini: MiniPlayer
    private var previewJob: Job? = null
    private var index: SearchIndex? = null

    private val kind get() = if (guideMode) "guide" else "all"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySearchBinding.inflate(layoutInflater)
        setContentView(binding.root)
        mini = MiniPlayer(this, binding.searchPlayer, binding.searchPlayerHint)
        binding.results.layoutManager = LinearLayoutManager(this)
        binding.results.adapter = adapter
        // With more than one provider, say which one is being searched.
        app.xtrmeplayer.data.CredentialStore(this).all().let { all ->
            if (all.size > 1) all.firstOrNull { it.id == app.xtrmeplayer.data.ProviderState.activeId(this) }?.let { binding.searchHeading.text = "Search  \u00B7  ${it.name}" }
        }
        binding.close.setOnClickListener { finish() }
        binding.speak.scaleOnFocus(1.05f)
        binding.speak.setOnClickListener { speak() }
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

    /** Full screen on a channel: if the preview is already playing it, hand that stream over (no second connection, no black gap). */
    private fun openFullScreen(channel: app.xtrmeplayer.data.Channel, among: List<String>? = null) {
        if (mini.active && mini.channel?.id == channel.id) mini.handOff() else mini.release()
        startActivity(if (among != null) PlayerActivity.channelIntent(this, channel.id, among) else PlayerActivity.channelIntent(this, channel.id, "*", false))
    }

    private val speech = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        val said = result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!said.isNullOrBlank()) { binding.query.setText(said); binding.query.setSelection(said.length); binding.results.requestFocus() }
    }

    /** Voice search through the system's speech recogniser (the Google app on Google TV). */
    private fun speak() {
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say a channel, movie or programme")
        try { speech.launch(intent) } catch (_: Exception) { Toast.makeText(this, "Voice search is not available on this device", Toast.LENGTH_LONG).show() }
    }

    override fun onStart() { super.onStart(); mini.resume() }
    override fun onResume() { super.onResume(); mini.adoptReturned() }
    override fun onStop() { super.onStop(); previewJob?.cancel(); mini.stop() }
    override fun onDestroy() { super.onDestroy(); mini.destroy() }

    /** A highlighted channel or programme plays in the preview window once the cursor has rested on it for a moment. */
    private fun onRowFocused(row: Row.Item) {
        previewJob?.cancel()
        val preview = row.preview ?: return
        binding.previewTitle.text = preview.programme?.title ?: preview.channel.name
        binding.previewSub.text = row.subtitle
        previewJob = lifecycleScope.launch {
            delay(maxOf(prefs.previewDelaySeconds, 1) * 1000L)
            val programme = preview.programme
            if (programme != null && programme.stop <= System.currentTimeMillis()) mini.playUrl(catchupUrl(preview.channel, programme))
            else mini.play(preview.channel)
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        // Page up and down (whatever keys are set in Remote keys) move through the results.
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            val key = app.xtrmeplayer.data.KeyMapStore.get(this).resolve(app.xtrmeplayer.data.KeyContext.BROWSE, event.keyCode)
            if (key == app.xtrmeplayer.data.KeyAction.PAGE_UP || key == app.xtrmeplayer.data.KeyAction.PAGE_DOWN) {
                val direction = if (key == app.xtrmeplayer.data.KeyAction.PAGE_UP) -1 else 1
                // At the first or last row of a page, Page Up/Down changes page instead of scrolling.
                val at = binding.results.focusedChild?.let { binding.results.getChildAdapterPosition(it) } ?: -1
                val edge = (direction > 0 && at == adapter.itemCount - 1) || (direction < 0 && at == 0)
                if (edge && adapter.goTo(adapter.page + direction)) return true
                if (pageList(binding.results, direction) != null) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private var statusBase = ""
    private fun updateStatus() {
        binding.searchStatus.text = statusBase + if (adapter.pageCount > 1) "  \u00B7  page ${adapter.page + 1} of ${adapter.pageCount}  \u00B7  Page Up/Down or the last row changes page" else ""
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
            guideSections = withContext(Dispatchers.IO) { if (guideMode) searchGuide(q) else searchLibrary(q) }
            // Library search with a single kind of hit opens that list straight away; otherwise a menu of the kinds comes first.
            openSection = if (!guideMode && guideSections.size == 1) 0 else null
            renderGuide()
            val count = guideSections.sumOf { it.second.size }
            binding.searchProgress.visibility = android.view.View.INVISIBLE
            statusBase = if (count == 0) "Nothing found for \"$q\"" + (if (guideMode) guideRange() else "") else "$count results"
            updateStatus()
        }
    }

    // Both searches show a small menu first (Channels / Movies / Series, or Catch-up / On now / Future, with counts); choosing one opens its list.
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
        } else listOf<Row>(Row.Header("${guideSections[open].first} (${guideSections[open].second.size})" + if (guideSections.size > 1) "  \u00B7  Back returns to the menu" else "")) + guideSections[open].second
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

    private fun searchLibrary(q: String): List<Pair<String, List<Row.Item>>> {
        val hide = prefs.hideAdult
        val channels = db.searchChannels(q, hide, limit = 2000)
        val groups = groupNames()
        val among = channels.map { it.id }
        val channelRows = channels.map { c ->
            Row.Item((if (c.number > 0) "${c.number}  " else "") + c.name, "Live channel  ·  " + groups[c.categoryId].let { if (it.isNullOrBlank()) "" else "$it  ·  " } + "select to watch", preview = Row.Preview(c)) {
                remember(); openFullScreen(c, among)
            }
        }
        val movieRows = db.searchMedia("movies", q, hide, limit = 2000).map { m ->
            Row.Item(m.name, listOf("Movie", m.rating.takeIf { it.isNotBlank() }?.let { "rated $it" }).filterNotNull().joinToString("  ·  ")) {
                remember(); startActivity(DetailsActivity.intent(this, "movies", m.id, m.name))
            }
        }
        val seriesRows = db.searchMedia("series", q, hide, limit = 2000).map { s ->
            Row.Item(s.name, "Series  ·  select to see the episodes") {
                remember(); startActivity(DetailsActivity.intent(this, "series", s.id, s.name))
            }
        }
        return buildList {
            if (channelRows.isNotEmpty()) add("Channels" to channelRows)
            if (movieRows.isNotEmpty()) add("Movies" to movieRows)
            if (seriesRows.isNotEmpty()) add("Series" to seriesRows)
        }
    }

    private var groupNamesCache: Map<String, String>? = null
    private fun groupNames(): Map<String, String> = groupNamesCache ?: db.categories("live").associate { it.id to it.name }.also { groupNamesCache = it }

    private fun searchGuide(q: String): List<Pair<String, List<Row.Item>>> {
        val hide = prefs.hideAdult
        val idx = index ?: SearchIndex(db, db.channels(hideAdult = hide)).also { index = it }
        val now = System.currentTimeMillis()
        val onNow = mutableListOf<Row.Item>()
        val upcoming = mutableListOf<Row.Item>()
        val replays = mutableListOf<Row.Item>()
        // Reach back far enough to find what already aired; only archive channels can replay it. Asked for separately: in one
        // list from the oldest on, a common word ("news") used up the limit on last week and nothing on now was found.
        for (p in db.programmesEnded(q, now - 7 * 24 * 3_600_000L, now) + db.programmesMatching(q, now)) {
            for (channel in idx.channelsFor(p.channelId).take(2)) {
                val label = (if (channel.number > 0) "${channel.number}  " else "") + channel.name +
                    (groupNames()[channel.categoryId]?.takeIf { it.isNotBlank() }?.let { "  ·  $it" } ?: "")
                if (p.stop <= now) {
                    if (Catchup.canReplay(channel, p, now)) {
                        replays += Row.Item(p.title, "$label  ·  aired ${airedText(p.start)}  ·  select to replay", preview = Row.Preview(channel, p)) {
                            remember(); playCatchup(channel, p) { mini.release() }
                        }
                    }
                } else if (p.start <= now) {
                    onNow += Row.Item(p.title, "$label  ·  until ${time(p.stop)}", preview = Row.Preview(channel, p)) {
                        remember(); openFullScreen(channel)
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
            if (replays.isNotEmpty()) add("Catch-up" to replays.toList())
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
        class Item(val title: String, val subtitle: String, val onLongClick: (() -> Unit)? = null, val preview: Preview? = null, val onClick: () -> Unit) : Row
        /** What the preview window shows while a row is highlighted: a live channel, or a catch-up programme on it. */
        class Preview(val channel: app.xtrmeplayer.data.Channel, val programme: app.xtrmeplayer.data.Programme? = null)
    }

    private inner class ResultAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var all: List<Row> = emptyList()
        private var shown: List<Row> = emptyList()
        var page = 0
            private set
        val pageCount get() = maxOf(1, (all.size + PAGE_ROWS - 1) / PAGE_ROWS)

        /** Every row of the result; the adapter shows [PAGE_ROWS] at a time with Previous and Next rows around them. */
        var rows: List<Row>
            get() = shown
            set(value) { all = value; page = 0; render() }

        fun goTo(target: Int): Boolean {
            if (target !in 0 until pageCount || target == page) return false
            page = target
            render()
            updateStatus()
            binding.results.scrollToPosition(0)
            binding.results.post { binding.results.findViewHolderForAdapterPosition(if (page > 0) 1 else 0)?.itemView?.requestFocus() }
            return true
        }

        private fun render() {
            val from = page * PAGE_ROWS
            val slice = all.drop(from).take(PAGE_ROWS)
            val list = mutableListOf<Row>()
            if (page > 0) list += Row.Item("\u25C2  Previous page  (page $page of $pageCount)", "") { goTo(page - 1) }
            // A page that starts part-way through a section repeats the section's heading.
            if (slice.firstOrNull() is Row.Item) all.take(from).lastOrNull { it is Row.Header }?.let { list += it }
            list += slice
            if (page < pageCount - 1) list += Row.Item("Next page  \u25B8  (page ${page + 2} of $pageCount)", "") { goTo(page + 1) }
            shown = list
            notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) object : RecyclerView.ViewHolder(RowHeaderBinding.inflate(inflater, parent, false).root) {}
            else {
                val root = RowResultBinding.inflate(inflater, parent, false).root
                val holder = object : RecyclerView.ViewHolder(root) {}
                root.scaleOnFocus(1.02f) { _, focused ->
                    if (focused) holder.bindingAdapterPosition.takeIf { it >= 0 }?.let { (rows.getOrNull(it) as? Row.Item)?.let(::onRowFocused) }
                }
                holder
            }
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
        private const val PAGE_ROWS = 60
        private const val EXTRA_QUERY = "query"
        private const val EXTRA_GUIDE = "guide"
        fun intent(context: Context, query: String? = null, guide: Boolean = false) =
            Intent(context, SearchActivity::class.java).putExtra(EXTRA_QUERY, query).putExtra(EXTRA_GUIDE, guide)
    }
}
