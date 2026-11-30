package app.xtrmeplayer.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.R
import app.xtrmeplayer.data.EpgRepository
import coil.load
import app.xtrmeplayer.databinding.ActivityPlayerBinding
import app.xtrmeplayer.net.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerActivity : AppCompatActivity() {
    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private val db by lazy { PlayerDb.get(this) }
    private val epg by lazy { EpgRepository.get(this) }
    private val client by lazy { XtreamClient(CredentialStore(this).load()) }

    /** The list the user opened the player from; channel up/down zaps inside it, never outside. */
    private var channels = listOf<Channel>()
    private var position = 0
    private var currentUrl: String? = null
    private var currentLive = false
    private var retries = 0
    private var epgJob: Job? = null
    private val retryPlayback = Runnable { player?.let { it.prepare(); it.playWhenReady = true } }
    private val hideOverlay = Runnable { binding.channelOverlay.visibility = View.GONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // The player has nothing to type into. Keep the keyboard service out of this window so it can never
        // sit in front of the arrow keys that change channel.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        savedInstanceState?.let { position = it.getInt(STATE_POSITION) }
        lifecycleScope.launch { loadSource(savedInstanceState != null) }
    }

    private suspend fun loadSource(restored: Boolean) {
        val channelId = intent.getStringExtra(EXTRA_CHANNEL)
        if (channelId != null) {
            val categoryId = intent.getStringExtra(EXTRA_CATEGORY) ?: "*"
            val favourites = intent.getBooleanExtra(EXTRA_FAVOURITES, false)
            val hideAdult = AppPrefs(this).hideAdult
            val list = withContext(Dispatchers.IO) {
                val group = db.channels(categoryId, favourites, hideAdult)
                // The requested channel is always playable even if a filter would hide it from the list.
                if (group.any { it.id == channelId }) group else listOfNotNull(db.channel(channelId)) + group
            }
            channels = list
            if (!restored) position = list.indexOfFirst { it.id == channelId }.coerceAtLeast(0)
            if (list.isEmpty()) { finish(); return }
            // Live TV has nothing to pause or seek; the player's own control bar only sat on the picture and dimmed it.
            binding.playerView.useController = false
            ensurePlayer()
            playChannel(position)
        } else {
            val url = intent.getStringExtra(EXTRA_EPISODE_URL) ?: intent.getStringExtra(EXTRA_MOVIE)?.let { id ->
                withContext(Dispatchers.IO) { db.mediaItem("movies", id) }?.let { client.movieUrl(it.id, it.extension) }
            }
            if (url == null) { finish(); return }
            ensurePlayer()
            play(url, false)
        }
    }

    override fun onStart() {
        super.onStart()
        // The player is released in onStop; rebuild and resume after Home / app switching.
        if (player == null && (channels.isNotEmpty() || currentUrl != null)) {
            ensurePlayer()
            currentUrl?.let { play(it, currentLive) }
        }
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder()
                    .header("User-Agent", client.credentials.userAgent)
                    .header("Accept", "*/*")
                    .header("Connection", "close")
                    .build())
            }
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        return ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(http)))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build().also { exo ->
                player = exo
                binding.playerView.player = exo
                binding.playerView.controllerShowTimeoutMs = 4000
                exo.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) retries = 0 }
                    override fun onPlayerError(error: PlaybackException) {
                        // Live streams drop now and then; try again a few times before bothering the user.
                        if (currentLive && retries < MAX_RETRIES) {
                            retries++
                            binding.playerView.removeCallbacks(retryPlayback)
                            binding.playerView.postDelayed(retryPlayback, 1500L * retries)
                        } else {
                            Toast.makeText(this@PlayerActivity, "Playback failed: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
                        }
                    }
                })
            }
    }

    private fun playChannel(index: Int) {
        if (channels.isEmpty()) return
        position = (index + channels.size) % channels.size
        val channel = channels[position]
        android.util.Log.i("PlayerActivity", "playing channel ${channel.id} (${channel.name}) at $position of ${channels.size}")
        retries = 0
        play(client.liveUrl(channel.id), true)
        binding.channelTitle.text = (if (channel.number > 0) "${channel.number}  " else "") + channel.name
        binding.programmeTitle.text = ""
        binding.nextTitle.text = ""
        binding.programmeProgress.visibility = View.INVISIBLE
        binding.channelLogo.load(channel.logo) { placeholder(R.drawable.logo_tile); error(R.drawable.logo_tile) }
        showOverlay()
        showProgramme(channel)
    }

    private fun showProgramme(channel: Channel) {
        epgJob?.cancel()
        epgJob = lifecycleScope.launch {
            val now = System.currentTimeMillis()
            val listing = epg.nowNext(channel, now).ifEmpty {
                epg.schedule(channel, now, now + 6 * 60 * 60_000L).take(2)
            }
            val current = listing.firstOrNull()
            binding.programmeTitle.text = current?.let { "${time(it.start)}  ${it.title}" } ?: "No programme information"
            binding.programmeProgress.visibility = if (current != null && current.start <= now) View.VISIBLE else View.INVISIBLE
            current?.let { binding.programmeProgress.progress = progressPercent(it, now) }
            binding.nextTitle.text = listing.getOrNull(1)?.let { "Next  ${time(it.start)}  ${it.title}" } ?: ""
        }
    }

    private fun showOverlay() {
        binding.channelOverlay.visibility = View.VISIBLE
        binding.channelOverlay.removeCallbacks(hideOverlay)
        binding.channelOverlay.postDelayed(hideOverlay, 5000)
    }

    private fun play(url: String, live: Boolean) {
        currentUrl = url
        currentLive = live
        val item = MediaItem.Builder().setUri(url)
            .setMimeType(if (live) MimeTypes.VIDEO_MP2T else null)
            .build()
        val exo = ensurePlayer()
        exo.setMediaItem(item)
        exo.prepare()
        exo.playWhenReady = true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            android.util.Log.i("PlayerActivity", "key ${KeyEvent.keyCodeToString(event.keyCode)} repeat=${event.repeatCount} live=$currentLive position=$position of ${channels.size}")
        }
        if (currentLive && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { playChannel(position - 1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT -> { playChannel(position + 1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    channels.getOrNull(position)?.let { showProgramme(it) }
                    showOverlay()
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_POSITION, position)
    }

    override fun onStop() {
        super.onStop()
        binding.playerView.removeCallbacks(retryPlayback)
        binding.playerView.player = null
        player?.release()
        player = null
    }

    companion object {
        private const val MAX_RETRIES = 3
        private const val STATE_POSITION = "position"
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_CATEGORY = "category"
        const val EXTRA_FAVOURITES = "favourites"
        const val EXTRA_MOVIE = "movie"
        const val EXTRA_EPISODE_URL = "episode_url"
        const val EXTRA_TITLE = "title"
        fun channelIntent(context: Context, id: String, categoryId: String = "*", favouritesOnly: Boolean = false) =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_CHANNEL, id).putExtra(EXTRA_CATEGORY, categoryId).putExtra(EXTRA_FAVOURITES, favouritesOnly)
        fun mediaIntent(context: Context, id: String) = Intent(context, PlayerActivity::class.java).putExtra(EXTRA_MOVIE, id)
        fun episodeIntent(context: Context, url: String, title: String) = Intent(context, PlayerActivity::class.java)
            .putExtra(EXTRA_EPISODE_URL, url).putExtra(EXTRA_TITLE, title)
    }
}
