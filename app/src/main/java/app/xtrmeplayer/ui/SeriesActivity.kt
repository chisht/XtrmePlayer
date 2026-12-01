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

class SeriesActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySeriesBinding
    private val db by lazy { PlayerDb.get(this) }
    private val seriesId by lazy { intent.getStringExtra(EXTRA_ID).orEmpty() }
    private val episodes = mutableListOf<Episode>()
    private var watch = mapOf<String, app.xtrmeplayer.data.WatchState>()
    private lateinit var adapter: Adapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeriesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = intent.getStringExtra(EXTRA_NAME)
        binding.close.setOnClickListener { finish() }
        binding.episodes.layoutManager = LinearLayoutManager(this)
        adapter = Adapter()
        binding.episodes.adapter = adapter
        lifecycleScope.launch {
            binding.status.text = "Loading episodes…"
            try {
                val loaded = withContext(Dispatchers.IO) {
                    val cached = db.episodes(seriesId)
                    if (cached.isNotEmpty()) cached else XtreamClient(CredentialStore(this@SeriesActivity).load()).seriesInfo(seriesId).also { db.replaceEpisodes(seriesId, it) }
                }
                episodes.clear(); episodes.addAll(loaded); adapter.notifyDataSetChanged()
                refreshWatch()
                binding.status.text = "${loaded.size} episodes"
            } catch (e: Exception) { binding.status.text = e.message ?: "Unable to load episodes" }
        }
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

    /** Reloads what has been watched and redraws only the episodes that changed, so focus stays put. */
    private fun refreshWatch() {
        lifecycleScope.launch {
            val new = withContext(Dispatchers.IO) {
                app.xtrmeplayer.data.overlayEpisodes(intent.getStringExtra(EXTRA_NAME).orEmpty(), episodes.toList(), db.watchMap("episode"),
                    app.xtrmeplayer.data.TraktCache(this@SeriesActivity).load())
            }
            val old = watch
            watch = new
            episodes.forEachIndexed { index, e -> if (old[e.id] != new[e.id]) adapter.notifyItemChanged(index) }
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
        override fun getItemCount() = episodes.size
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val episode = episodes[position]
            val state = watch[episode.id]
            val mark = when {
                state?.watched == true -> "\u2713 "
                app.xtrmeplayer.data.WatchProgress.inProgress(state) -> "\u25B6 ${app.xtrmeplayer.data.WatchProgress.clock(state!!.positionMs)}  "
                else -> ""
            }
            holder.binding.title.text = mark + "S${episode.season} E${episode.number}  ${episode.title}"
            holder.binding.description.text = episode.plot.ifBlank { "Play episode" }
            holder.binding.image.load(episode.image) { placeholder(app.xtrmeplayer.R.drawable.poster_placeholder); error(app.xtrmeplayer.R.drawable.poster_placeholder) }
            holder.itemView.setOnClickListener { play(episode) }
            holder.itemView.onOptions { episodeOptions(episode) }
        }
    }

    companion object {
        private const val EXTRA_ID = "id"; private const val EXTRA_NAME = "name"
        fun intent(context: Context, id: String, name: String) = Intent(context, SeriesActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_NAME, name)
    }
}
