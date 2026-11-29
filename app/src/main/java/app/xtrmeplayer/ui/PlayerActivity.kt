package app.xtrmeplayer.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.databinding.ActivityPlayerBinding
import app.xtrmeplayer.net.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerActivity : AppCompatActivity() {
    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private val db by lazy { PlayerDb.get(this) }
    private val client by lazy { XtreamClient(CredentialStore(this).load()) }
    private var channels = listOf<Channel>()
    private var channelId: String? = null
    private var movieId: String? = null
    private var episodeUrl: String? = null
    private var position = 0

    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        channelId = intent.getStringExtra(EXTRA_CHANNEL)
        movieId = intent.getStringExtra(EXTRA_MOVIE)
        episodeUrl = intent.getStringExtra(EXTRA_EPISODE_URL)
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
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(http)))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build().also {
                binding.playerView.player = it
                binding.playerView.controllerShowTimeoutMs = 4000
                it.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        Toast.makeText(this@PlayerActivity, "Playback failed: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
                    }
                })
            }
        lifecycleScope.launch {
            if (channelId != null) {
                channels = withContext(Dispatchers.IO) { db.channels() }
                channelId?.let { id -> position = channels.indexOfFirst { it.id == id }.coerceAtLeast(0) }
                if (channels.isNotEmpty()) playChannel(position)
            } else {
                val url = episodeUrl ?: movieId?.let { id ->
                    withContext(Dispatchers.IO) { db.mediaItem("movies", id) }?.let { client.movieUrl(it.id, it.extension) }
                }
                if (url == null) { finish(); return@launch }
                play(url, intent.getStringExtra(EXTRA_TITLE) ?: "Movie", false)
            }
        }
    }

    private fun playChannel(index: Int) {
        if (channels.isEmpty()) return
        position = (index + channels.size) % channels.size
        val channel = channels[position]
        channelId = channel.id
        play(client.liveUrl(channel.id), channel.name, true)
        binding.channelTitle.text = (if (channel.number > 0) "${channel.number}  " else "") + channel.name
        val programme = db.nowNext(channel.epgId).firstOrNull()
        binding.programmeTitle.text = programme?.let { "${time(it.start)}  ${it.title}" } ?: ""
        binding.channelOverlay.visibility = View.VISIBLE
        binding.channelOverlay.removeCallbacks(hideOverlay)
        binding.channelOverlay.postDelayed(hideOverlay, 5000)
    }

    private val hideOverlay = Runnable { binding.channelOverlay.visibility = View.GONE }

    private fun play(url: String, title: String, live: Boolean) {
        val item = MediaItem.Builder().setUri(url)
            .setMimeType(if (live) androidx.media3.common.MimeTypes.VIDEO_MP2T else null)
            .build()
        player?.setMediaItem(item)
        player?.prepare()
        player?.playWhenReady = true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (channelId != null && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { playChannel(position - 1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { playChannel(position + 1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    binding.channelOverlay.visibility = View.VISIBLE
                    binding.channelOverlay.removeCallbacks(hideOverlay)
                    binding.channelOverlay.postDelayed(hideOverlay, 5000)
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        binding.playerView.player = null
        player?.release()
        player = null
    }

    companion object {
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_MOVIE = "movie"
        const val EXTRA_EPISODE_URL = "episode_url"
        const val EXTRA_TITLE = "title"
        fun channelIntent(context: Context, id: String) = Intent(context, PlayerActivity::class.java).putExtra(EXTRA_CHANNEL, id)
        fun mediaIntent(context: Context, id: String) = Intent(context, PlayerActivity::class.java).putExtra(EXTRA_MOVIE, id)
        fun episodeIntent(context: Context, url: String, title: String) = Intent(context, PlayerActivity::class.java)
            .putExtra(EXTRA_EPISODE_URL, url).putExtra(EXTRA_TITLE, title)
    }
}
