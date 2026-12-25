package app.xtrmeplayer.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.DetailsCache
import app.xtrmeplayer.data.MediaDetails
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.data.WatchProgress
import app.xtrmeplayer.databinding.ActivityDetailsBinding
import app.xtrmeplayer.net.XtreamClient
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A movie or series page between the list and playback: poster, plot, cast, and what you can do (play or resume, start over,
 * trailer, mark watched). The provider's details are fetched once and kept. Providers that give none still get a working page.
 */
class DetailsActivity : ThemedActivity() {
    private lateinit var binding: ActivityDetailsBinding
    private val db by lazy { PlayerDb.get(this) }
    private val kind by lazy { intent.getStringExtra(EXTRA_KIND).orEmpty() }
    private val id by lazy { intent.getStringExtra(EXTRA_ID).orEmpty() }
    private val name by lazy { intent.getStringExtra(EXTRA_NAME).orEmpty() }
    private val isMovie get() = kind == "movies"
    private var trailer = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDetailsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        for (b in listOf(binding.playButton, binding.restartButton, binding.trailerButton, binding.watchedButton, binding.closeDetails)) b.scaleOnFocus(1.05f)
        binding.detailsTitle.text = name
        binding.closeDetails.setOnClickListener { finish() }
        binding.playButton.setOnClickListener {
            if (isMovie) startActivity(PlayerActivity.mediaIntent(this, id)) else startActivity(SeriesActivity.intent(this, id, name))
        }
        binding.restartButton.setOnClickListener { startActivity(PlayerActivity.mediaIntent(this, id).putExtra(PlayerActivity.EXTRA_FROM_START, true)) }
        binding.trailerButton.setOnClickListener {
            val link = if (trailer.startsWith("http")) trailer else "https://www.youtube.com/watch?v=$trailer"
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) } catch (_: Exception) { Toast.makeText(this, "No app on this TV can play the trailer", Toast.LENGTH_LONG).show() }
        }
        binding.watchedButton.setOnClickListener {
            val watched = db.watch("movie:$id")?.watched == true
            db.setWatched("movie:$id", name, !watched)
            refreshButtons()
        }
        // What the list already knows, straight away; the provider's details fill in a moment later.
        val item = db.mediaItem(kind, id)
        if (item != null) {
            binding.detailsPlot.text = item.plot
            show(MediaDetails(plot = item.plot, rating = item.rating, poster = item.image))
        }
        lifecycleScope.launch {
            val cached = withContext(Dispatchers.IO) { DetailsCache.load(this@DetailsActivity, kind, id) }
            var known = cached ?: MediaDetails(plot = item?.plot.orEmpty(), rating = item?.rating.orEmpty(), poster = item?.image.orEmpty())
            var keep = cached != null
            val playlist = withContext(Dispatchers.IO) { CredentialStore(this@DetailsActivity).load().isPlaylist }
            if (cached != null) show(cached)
            else if (playlist) keep = true // a playlist has no details to ask for
            else try {
                val fetched = withContext(Dispatchers.IO) { XtreamClient(CredentialStore(this@DetailsActivity).load()).details(kind, id) }
                if (fetched != MediaDetails()) DetailsCache.save(this@DetailsActivity, kind, id, fetched) // an empty answer is asked for again next time
                keep = true
                known = fetched
                show(fetched)
            } catch (_: Exception) { /* the page still works without them */ }
            // The user's own TMDB key fills in what is still missing. Adult titles are never sent anywhere.
            val key = app.xtrmeplayer.data.AppPrefs(this@DetailsActivity).tmdbKey
            val gaps = known.plot.isBlank() || known.cast.isBlank() || known.backdrop.isBlank() || known.trailer.isBlank() || known.poster.isBlank()
            if (key.isNotBlank() && item?.adult == false && gaps && !known.completed) try {
                val full = withContext(Dispatchers.IO) { app.xtrmeplayer.data.Tmdb(key, XtreamClient.defaultHttp()).complete(name, isMovie, known) }
                if (full != null) show(full)
                if (keep) DetailsCache.save(this@DetailsActivity, kind, id, (full ?: known).copy(completed = true)) // asked once, found or not
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { app.xtrmeplayer.data.CrashLog.note(this@DetailsActivity, "TMDB lookup failed", e) }
        }
        binding.playButton.requestFocus()
    }

    override fun onResume() { super.onResume(); refreshButtons() }

    private fun show(d: MediaDetails) {
        val fallback = db.mediaItem(kind, id)
        binding.detailsMeta.text = listOf(d.year, d.rating.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" }, d.runtime, d.genre)
            .filter { !it.isNullOrBlank() }.joinToString("   ·   ")
        binding.detailsPlot.text = d.plot.ifBlank { fallback?.plot.orEmpty() }.ifBlank { "No description from the provider." }
        binding.detailsPeople.text = listOf(
            d.director.takeIf { it.isNotBlank() }?.let { "Director: $it" },
            d.cast.takeIf { it.isNotBlank() }?.let { "Cast: $it" },
        ).filterNotNull().joinToString("\n")
        val poster = d.poster.ifBlank { fallback?.image.orEmpty() }
        if (poster.startsWith("http")) binding.poster.load(poster) { crossfade(true) }
        if (d.backdrop.startsWith("http")) binding.backdrop.load(d.backdrop) { crossfade(true) }
        trailer = d.trailer
        binding.trailerButton.visibility = if (trailer.isBlank()) View.GONE else View.VISIBLE
    }

    private fun refreshButtons() {
        if (!isMovie) { binding.playButton.text = "Seasons and episodes"; return }
        val state = db.watch("movie:$id")
        val resume = WatchProgress.resumePoint(state)
        binding.playButton.text = if (resume > 0) "Resume from ${WatchProgress.clock(resume)}" else if (state?.watched == true) "Watch again" else "Play"
        binding.restartButton.visibility = if (resume > 0) View.VISIBLE else View.GONE
        binding.watchedButton.visibility = View.VISIBLE
        binding.watchedButton.text = if (state?.watched == true) "Mark as not watched" else "Mark as watched"
    }

    companion object {
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_ID = "id"
        private const val EXTRA_NAME = "name"
        fun intent(context: Context, kind: String, id: String, name: String) =
            Intent(context, DetailsActivity::class.java).putExtra(EXTRA_KIND, kind).putExtra(EXTRA_ID, id).putExtra(EXTRA_NAME, name)
    }
}
