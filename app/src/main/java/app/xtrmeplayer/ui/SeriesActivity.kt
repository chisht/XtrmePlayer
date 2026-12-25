package app.xtrmeplayer.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.Episode
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.databinding.ActivitySeriesBinding
import app.xtrmeplayer.databinding.RowEpisodeBinding
import app.xtrmeplayer.net.XtreamClient
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SeriesActivity : ThemedActivity() {
    private lateinit var binding: ActivitySeriesBinding
    private val db by lazy { PlayerDb.get(this) }
    private val seriesId by lazy { intent.getStringExtra(EXTRA_ID).orEmpty() }
    private val episodes = mutableListOf<Episode>()
    /** What the list shows: the seasons of the series, or the episodes of the season that was opened. */
    private sealed interface Row { class Season(val number: Int, val count: Int) : Row; class Ep(val episode: Episode) : Row }
    private var rows: List<Row> = emptyList()
    private var openSeason: Int? = null
    private val seasonNumbers get() = episodes.map { it.season }.distinct().sorted()
    private val backToSeasons = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { val left = openSeason; openSeason = null; showRows(focusSeason = left) }
    }
    private var watch = mapOf<String, app.xtrmeplayer.data.WatchState>()
    private lateinit var adapter: Adapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeriesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = intent.getStringExtra(EXTRA_NAME)
        binding.close.setOnClickListener { if (openSeason != null) backToSeasons.handleOnBackPressed() else finish() }
        onBackPressedDispatcher.addCallback(this, backToSeasons)
        binding.episodes.layoutManager = LinearLayoutManager(this)
        adapter = Adapter()
        binding.episodes.adapter = adapter
        lifecycleScope.launch {
            binding.status.text = "Loading episodes…"
            var refresh = false
            try {
                val loaded = withContext(Dispatchers.IO) {
                    val stored = db.episodes(seriesId)
                    val cached = if (stored.isNotEmpty()) app.xtrmeplayer.data.EpisodeCache.merge(this@SeriesActivity, seriesId, stored) else null
                    // No cache (expired, or cleared by Android): fetch again. Offline, the stored titles and dates still show.
                    refresh = cached != null && app.xtrmeplayer.data.EpisodeCache.isStale(this@SeriesActivity, seriesId)
                    cached ?: try { download() } catch (e: Exception) { if (stored.isNotEmpty()) stored else throw e }
                }
                episodes.clear(); episodes.addAll(loaded)
                // One season: straight to its episodes. Several: the seasons first, like the series' own page.
                openSeason = seasonNumbers.singleOrNull()
                showRows()
                refreshWatch()
                if (refresh) lookForNewEpisodes()
            } catch (e: Exception) { binding.status.text = e.message ?: "Unable to load episodes" }
        }
    }

    private suspend fun download(): List<Episode> =
        XtreamClient(CredentialStore(this).load()).seriesInfo(seriesId).also {
            db.replaceEpisodes(seriesId, it); app.xtrmeplayer.data.EpisodeCache.save(this, seriesId, it)
        }

    /** The saved list is on screen already; if the provider has added or removed episodes since, show that without moving the cursor. */
    private suspend fun lookForNewEpisodes() {
        val latest = try { withContext(Dispatchers.IO) { download() } }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { return } // offline: the saved list will do
        if (latest.isEmpty() || latest.map { it.id } == episodes.map { it.id }) return
        val focused = binding.episodes.focusedChild?.let { binding.episodes.getChildAdapterPosition(it) }?.let(rows::getOrNull)
        episodes.clear(); episodes.addAll(latest)
        if (openSeason != null && openSeason !in seasonNumbers) openSeason = null
        showRows((focused as? Row.Season)?.number, (focused as? Row.Ep)?.episode?.id)
        refreshWatch()
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            val key = app.xtrmeplayer.data.KeyMapStore.get(this).resolve(app.xtrmeplayer.data.KeyContext.BROWSE, event.keyCode)
            if (key == app.xtrmeplayer.data.KeyAction.PAGE_UP || key == app.xtrmeplayer.data.KeyAction.PAGE_DOWN) {
                if (pageList(binding.episodes, if (key == app.xtrmeplayer.data.KeyAction.PAGE_UP) -1 else 1) != null) return true
            }
        }
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            app.xtrmeplayer.data.KeyMapStore.get(this).resolve(app.xtrmeplayer.data.KeyContext.BROWSE, event.keyCode) == app.xtrmeplayer.data.KeyAction.OPTIONS &&
            currentFocus?.performLongClick() == true) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        refreshWatch()
    }

    private fun showRows(focusSeason: Int? = null, focusEpisode: String? = null) {
        val open = openSeason
        rows = if (open == null) seasonNumbers.map { n -> Row.Season(n, episodes.count { it.season == n }) }
               else episodes.filter { it.season == open }.map { Row.Ep(it) }
        backToSeasons.isEnabled = open != null && seasonNumbers.size > 1
        adapter.notifyDataSetChanged()
        binding.status.text = if (open == null) "${seasonNumbers.size} seasons  \u00B7  ${episodes.size} episodes  \u00B7  select a season"
            else (if (seasonNumbers.size > 1) "Season $open  \u00B7  " else "") + "${rows.size} episodes" + if (seasonNumbers.size > 1) "  \u00B7  Back returns to the seasons" else ""
        val at = rows.indexOfFirst { row ->
            when (row) { is Row.Season -> row.number == focusSeason; is Row.Ep -> row.episode.id == focusEpisode }
        }.coerceAtLeast(0)
        binding.episodes.scrollToPosition(at) // a row that is off screen has no view to focus
        binding.episodes.post {
            binding.episodes.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus()
        }
    }

    /** Reloads what has been watched and redraws only the episodes that changed, so focus stays put. */
    private fun refreshWatch() {
        lifecycleScope.launch {
            val new = withContext(Dispatchers.IO) {
                app.xtrmeplayer.data.overlayEpisodes(intent.getStringExtra(EXTRA_NAME).orEmpty(), episodes.toList(), db.watchMap("episode"),
                    app.xtrmeplayer.data.TraktCache(this@SeriesActivity).load())
            }
            val old = watch
            watch = new
            rows.forEachIndexed { index, row ->
                if (row is Row.Season) adapter.notifyItemChanged(index)
                else if (row is Row.Ep && old[row.episode.id] != new[row.episode.id]) adapter.notifyItemChanged(index)
            }
        }
    }

    private fun episodeOptions(episode: Episode) {
        val key = "episode:${episode.id}"
        val state = watch[episode.id]
        val label = "S${episode.season} E${episode.number}  ${episode.title}"
        val options = mutableListOf<Option>()
        if (app.xtrmeplayer.data.WatchProgress.inProgress(state)) options += Option("Start over") {
            lifecycleScope.launch { withContext(Dispatchers.IO) { db.setWatched(key, label, false) }; play(episode) }
        }
        val watched = state?.watched == true
        options += Option(if (watched) "Mark as unwatched" else "Mark as watched") {
            lifecycleScope.launch { withContext(Dispatchers.IO) { db.setWatched(key, label, !watched, seriesId) }; refreshWatch() }
        }
        showOptions(this, label, options)
    }

    private fun play(episode: Episode) {
        val client = XtreamClient(CredentialStore(this).load())
        startActivity(PlayerActivity.episodeIntent(this, client.episodeUrl(episode.id, episode.extension), "S${episode.season} E${episode.number}  ${episode.title}", "episode:${episode.id}", seriesId,
            intent.getStringExtra(EXTRA_NAME).orEmpty(), episode.season, episode.number))
    }

    inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        inner class Holder(val binding: RowEpisodeBinding) : RecyclerView.ViewHolder(binding.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(RowEpisodeBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        override fun getItemCount() = rows.size
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            if (row is Row.Season) {
                val watchedCount = episodes.count { it.season == row.number && watch[it.id]?.watched == true }
                holder.binding.title.text = "Season ${row.number}"
                val years = episodes.filter { it.season == row.number }.mapNotNull { Regex("(19|20)\\d\\d").find(it.airDate)?.value }.distinct().sorted()
                holder.binding.description.text = "${row.count} episodes" + (if (years.isNotEmpty()) "  \u00B7  " + (if (years.size > 1) "${years.first()}\u2013${years.last()}" else years.first()) else "") +
                    if (watchedCount > 0) "  \u00B7  $watchedCount watched" else ""
                // The season's first episode as its picture.
                holder.binding.image.load(episodes.firstOrNull { it.season == row.number }?.image) { placeholder(app.xtrmeplayer.R.drawable.poster_placeholder); error(app.xtrmeplayer.R.drawable.poster_placeholder) }
                holder.itemView.setOnClickListener { openSeason = row.number; showRows() }
                holder.itemView.setOnLongClickListener(null)
                return
            }
            val episode = (row as Row.Ep).episode
            val state = watch[episode.id]
            val mark = when {
                state?.watched == true -> "\u2713 "
                app.xtrmeplayer.data.WatchProgress.inProgress(state) -> "\u25B6 ${app.xtrmeplayer.data.WatchProgress.clock(state!!.positionMs)}  "
                else -> ""
            }
            holder.binding.title.text = mark + "S${episode.season} E${episode.number}  ${episode.title}"
            val meta = listOfNotNull(
                airedText(episode.airDate)?.let { "aired $it" }, episode.duration.takeIf { it.isNotBlank() },
                episode.rating.takeIf { it.isNotBlank() }?.let { "\u2605 $it" },
            ).joinToString("  \u00B7  ")
            holder.binding.description.text = listOf(meta, episode.plot).filter { it.isNotBlank() }.joinToString("\n").ifBlank { "Play episode" }
            holder.binding.image.load(episode.image) { placeholder(app.xtrmeplayer.R.drawable.poster_placeholder); error(app.xtrmeplayer.R.drawable.poster_placeholder) }
            holder.itemView.setOnClickListener { play(episode) }
            holder.itemView.onOptions { episodeOptions(episode) }
        }
    }

    /** "14 Mar 2024" from a yyyy-MM-dd date; whatever the provider sent when it is in another form; null when empty. */
    private fun airedText(raw: String): String? {
        if (raw.isBlank()) return null
        return try {
            val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(raw.take(10))
            java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(date!!)
        } catch (_: Exception) { raw }
    }

    companion object {
        private const val EXTRA_ID = "id"; private const val EXTRA_NAME = "name"
        fun intent(context: Context, id: String, name: String) = Intent(context, SeriesActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_NAME, name)
    }
}
