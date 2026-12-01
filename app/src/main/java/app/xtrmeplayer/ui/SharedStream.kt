package app.xtrmeplayer.ui

import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import app.xtrmeplayer.data.Channel

/**
 * A live stream passed between the mini player and the full-screen player while it keeps playing, so switching between
 * them only changes the picture's size: nothing is stopped, re-requested or re-buffered, and no second connection is used.
 * The screen giving the stream up [offer]s it, the next screen [take]s it. If nobody does within a few seconds the stream
 * is released, so a connection can never be left open by accident.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object SharedStream {
    private val handler = Handler(Looper.getMainLooper())
    private val expire = Runnable { release() }
    private var player: ExoPlayer? = null
    private var channel: Channel? = null

    fun offer(player: ExoPlayer, channel: Channel) {
        release()
        this.player = player
        this.channel = channel
        handler.postDelayed(expire, EXPIRE_MS)
    }

    /** The offered stream, if it is on this channel. */
    fun take(channelId: String): ExoPlayer? {
        val p = player ?: return null
        if (channel?.id != channelId) return null
        return clear(p)
    }

    /** Whatever was offered, with its channel. */
    fun takeAny(): Pair<ExoPlayer, Channel>? {
        val p = player ?: return null
        val c = channel ?: return null
        clear(p)
        return p to c
    }

    private fun clear(p: ExoPlayer): ExoPlayer {
        handler.removeCallbacks(expire)
        player = null; channel = null
        return p
    }

    fun release() {
        handler.removeCallbacks(expire)
        player?.release()
        player = null; channel = null
    }

    private const val EXPIRE_MS = 8_000L
}
