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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeriesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = intent.getStringExtra(EXTRA_NAME)
        binding.close.setOnClickListener { finish() }
        binding.episodes.layoutManager = LinearLayoutManager(this)
        val adapter = Adapter()
        binding.episodes.adapter = adapter
        lifecycleScope.launch {
            binding.status.text = "Loading episodes…"
            try {
                val loaded = withContext(Dispatchers.IO) {
                    val cached = db.episodes(seriesId)
                    if (cached.isNotEmpty()) cached else XtreamClient(CredentialStore(this@SeriesActivity).load()).seriesInfo(seriesId).also { db.replaceEpisodes(seriesId, it) }
                }
                episodes.clear(); episodes.addAll(loaded); adapter.notifyDataSetChanged()
                binding.status.text = "${loaded.size} episodes"
            } catch (e: Exception) { binding.status.text = e.message ?: "Unable to load episodes" }
        }
    }

    inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        inner class Holder(val binding: RowEpisodeBinding) : RecyclerView.ViewHolder(binding.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(RowEpisodeBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        override fun getItemCount() = episodes.size
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val episode = episodes[position]
            holder.binding.title.text = "S${episode.season} E${episode.number}  ${episode.title}"
            holder.binding.description.text = episode.plot.ifBlank { "Play episode" }
            holder.binding.image.load(episode.image) { placeholder(app.xtrmeplayer.R.drawable.poster_placeholder); error(app.xtrmeplayer.R.drawable.poster_placeholder) }
            holder.itemView.setOnClickListener {
                val client = XtreamClient(CredentialStore(this@SeriesActivity).load())
                startActivity(PlayerActivity.episodeIntent(this@SeriesActivity, client.episodeUrl(episode.id, episode.extension), episode.title))
            }
        }
    }

    companion object {
        private const val EXTRA_ID = "id"; private const val EXTRA_NAME = "name"
        fun intent(context: Context, id: String, name: String) = Intent(context, SeriesActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_NAME, name)
    }
}
