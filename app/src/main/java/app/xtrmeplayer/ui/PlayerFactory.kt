package app.xtrmeplayer.ui

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** One way to build the player, so the full-screen player and the mini player talk to the provider identically. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object PlayerFactory {
    /** [buffer] only changes how much is loaded ahead; leave it at Normal for live TV. */
    fun build(context: Context, userAgent: String, buffer: app.xtrmeplayer.data.BufferMode = app.xtrmeplayer.data.BufferMode.NORMAL, live: Boolean = false): ExoPlayer {
        val http = app.xtrmeplayer.net.XtreamClient.defaultHttp().newBuilder()
            .addInterceptor { chain ->
                val asked = chain.request().header("User-Agent") // a playlist can ask for its own
                chain.proceed(chain.request().newBuilder()
                    .header("User-Agent", asked ?: userAgent)
                    .header("Accept", "*/*")
                    .header("Connection", "close")
                    .build())
            }
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        // Live TV: start playing after a fraction of a second of video (the default waits for 2.5 s), which is most of the
        // delay when changing channels.
        val builder = ExoPlayer.Builder(context)
        if (buffer.isDefault && live) {
            builder.setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(10_000, 30_000, 600, 2_000)
                    .build(),
            )
        }
        if (!buffer.isDefault) {
            builder.setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(buffer.minMs, buffer.maxMs, buffer.startMs, buffer.rebufferMs)
                    .setTargetBufferBytes(buffer.maxBytes)
                    .setPrioritizeTimeOverSizeThresholds(false) // memory first: a small TV box must not run out of it
                    .build(),
            )
        }
        val request = StreamRequest(http, app.xtrmeplayer.net.PausableLiveSource.directory(context.cacheDir))
        return builder
            // Pause for a call or an assistant, and when headphones are unplugged; never talk over another app.
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setMediaSourceFactory(DefaultMediaSourceFactory(request))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
            .also {
                requests[it] = request
                it.videoChangeFrameRateStrategy = if (app.xtrmeplayer.data.AppPrefs(context).matchFrameRate)
                    androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                else androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
            }
    }

    /** How a player fetches what it plays: set anew for every stream by [load]. */
    private class StreamRequest(private val http: OkHttpClient, private val directory: java.io.File) : androidx.media3.datasource.DataSource.Factory {
        @Volatile var headers: Map<String, String> = emptyMap()
        @Volatile var pausable = false
        override fun createDataSource(): androidx.media3.datasource.DataSource =
            if (pausable) app.xtrmeplayer.net.PausableLiveSource(http, headers, directory)
            else OkHttpDataSource.Factory(http).setDefaultRequestProperties(headers).createDataSource()
    }
    private val requests = java.util.Collections.synchronizedMap(java.util.WeakHashMap<ExoPlayer, StreamRequest>())

    /** Starts [address], which may carry its own request headers (see StreamAddress). [live] is a live channel, which can be paused. */
    fun load(exo: ExoPlayer, address: String, live: Boolean, startMs: Long = 0) {
        val (url, headers) = app.xtrmeplayer.data.StreamAddress.split(address)
        requests[exo]?.let { it.headers = headers; it.pausable = live && liveMimeType(url) == MimeTypes.VIDEO_MP2T }
        val item = if (live) liveItem(url) else MediaItem.fromUri(url)
        if (startMs > 0) exo.setMediaItem(item, startMs) else exo.setMediaItem(item)
        exo.prepare()
        exo.playWhenReady = true
    }

    /** A live channel or a catch-up programme. Playlist (M3U) channels are often HLS, which is not an MPEG-TS stream. */
    fun liveItem(url: String): MediaItem = MediaItem.Builder().setUri(url).setMimeType(liveMimeType(url)).build()

    fun liveMimeType(url: String): String {
        val path = url.substringBefore('#').substringBefore('?').substringBefore('|')
        return if (path.endsWith(".m3u8", ignoreCase = true)) MimeTypes.APPLICATION_M3U8 else MimeTypes.VIDEO_MP2T
    }

    /** Opens the current live stream again from its live edge: after an error, or when the provider closed the connection. */
    fun restart(exo: ExoPlayer) {
        exo.stop()
        exo.seekToDefaultPosition()
        exo.prepare()
        exo.playWhenReady = true
    }

    /** A stream taken over from another screen may have failed or ended just before: then nothing would ever restart it. */
    fun revive(exo: ExoPlayer) {
        if (exo.playbackState == androidx.media3.common.Player.STATE_IDLE || exo.playbackState == androidx.media3.common.Player.STATE_ENDED) restart(exo)
    }

    /**
     * A stream handed to another screen keeps its video size, so the new picture frame is never told it and the
     * picture fills the frame instead of fitting it (looks zoomed). Tell it again.
     */
    fun refit(view: androidx.media3.ui.PlayerView, exo: ExoPlayer) {
        val size = exo.videoSize
        if (size.width <= 0 || size.height <= 0) return
        val frame = view.findViewById<androidx.media3.ui.AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame) ?: return
        frame.setAspectRatio(size.width * size.pixelWidthHeightRatio / size.height)
    }
}
