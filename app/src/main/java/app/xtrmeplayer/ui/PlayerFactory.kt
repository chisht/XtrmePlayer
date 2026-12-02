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
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder()
                    .header("User-Agent", userAgent)
                    .header("Accept", "*/*")
                    .header("Connection", "close")
                    .build())
            }
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        // Live TV: start playing after a fraction of a second of video (the default waits for 2.5 s), which is most of the
        // delay when changing channels. Transport streams also start on a non-IDR keyframe and detect frames without
        // access-unit delimiters, so the picture does not wait for the next full keyframe.
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory().setTsExtractorFlags(
            androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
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
        return builder
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(http), extractors))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
    }

    fun liveItem(url: String): MediaItem = MediaItem.Builder().setUri(url).setMimeType(MimeTypes.VIDEO_MP2T).build()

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
