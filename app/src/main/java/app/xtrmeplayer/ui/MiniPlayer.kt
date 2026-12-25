package app.xtrmeplayer.ui

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.ConnectionGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.net.XtreamClient

/**
 * The small picture next to the channel list. It owns one stream at a time and gives it up whenever the screen is
 * left, because every open stream counts against the provider's connection limit. Going full screen hands the running
 * stream over ([handOff]) instead of stopping it, and coming back takes it again ([resume]).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MiniPlayer(private val context: Context, private val view: PlayerView, private val hint: TextView) {
    private var player: ExoPlayer? = null
    private var retries = 0
    private var address = ""
    private val retry: Runnable = Runnable {
        val exo = player ?: return@Runnable
        val shown = channel
        if (shown != null) {
            val client = client()
            if (failures == 2) app.xtrmeplayer.net.LiveStreams.tryOther(client, shown.id)
            val now = app.xtrmeplayer.net.LiveStreams.url(AppPrefs(context), client, shown.id)
            if (now != address) { address = now; PlayerFactory.load(exo, now, live = true); return@Runnable }
        }
        PlayerFactory.restart(exo)
    }
    /** Errors in a row (a connection the provider merely closed does not count). */
    private var failures = 0
    private fun client() = XtreamClient(CredentialStore(context).load())

    /** Between onStart and onStop. A stream opened while the screen is hidden would play on in the background. */
    private var visible = false

    /** The channel in the window; kept after [release] so it can be picked up again when the screen returns. */
    var channel: Channel? = null
        private set
    val active: Boolean get() = player != null

    /** Called when the full-screen player gives a stream back (it may be on another channel than before). */
    var onAdopted: ((Channel) -> Unit)? = null

    private val scope: CoroutineScope = MainScope()
    private var starting: Job? = null

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) { 
            if (state == Player.STATE_READY) { retries = 0; failures = 0 }
            // A live channel never ends: the provider closed the connection. Open it again.
            if (state == Player.STATE_ENDED && channel != null && retries < MAX_RETRIES) retryLater()
        }
        private fun retryLater() {
            retries++
            view.removeCallbacks(retry)
            view.postDelayed(retry, 1500L * retries)
        }
        override fun onPlayerError(error: PlaybackException) {
            // An archive stream (no channel) that fails should say so, not loop.
            failures++
            if (channel != null && retries < MAX_RETRIES) retryLater() else {
                channel?.let { app.xtrmeplayer.net.LiveStreams.forget(client(), it.id) }
                hint.text = "Can't play this channel (${error.errorCodeName})"
                hint.visibility = View.VISIBLE
            }
        }
    }

    fun play(channel: Channel) {
        this.channel = channel
        AppPrefs(context).noteChannel(channel)
        if (!visible) return // [resume] starts it when the screen is back
        starting?.cancel() // the latest channel wins
        starting = scope.launch {
            val blocked = withContext(Dispatchers.IO) { ConnectionGate.blocked(context, ownOpen = player != null) }
            if (blocked != null) {
                release()
                hint.text = blocked
                hint.visibility = View.VISIBLE
            } else open(channel)
        }
    }

    /** A catch-up programme (an archive address) in the window, for previews. Not remembered as a channel. */
    fun playUrl(url: String) {
        channel = null
        if (!visible) return
        starting?.cancel()
        view.removeCallbacks(retry) // still for the channel that was on
        starting = scope.launch {
            val blocked = withContext(Dispatchers.IO) { ConnectionGate.blocked(context, ownOpen = player != null) }
            if (blocked != null) {
                release()
                hint.text = blocked
                hint.visibility = View.VISIBLE
            } else {
                val exo = player ?: create()
                PlayerFactory.load(exo, url, live = false)
                hint.visibility = View.GONE
            }
        }
    }

    private fun open(channel: Channel) {
        retries = 0; failures = 0
        view.removeCallbacks(retry)
        PlayerActivity.closeSmallWindow() // a picture-in-picture window would be a second stream
        val exo = player ?: create()
        address = app.xtrmeplayer.net.LiveStreams.url(AppPrefs(context), client(), channel.id)
        PlayerFactory.load(exo, address, live = true)
        hint.visibility = View.GONE
    }

    /** True from handing the stream to the full-screen player until it comes back (or turns out not to). */
    private var handedOff = false

    /**
     * The screen is visible again (onStart). Start the remembered channel, unless its stream is out with the full-screen
     * player: that one is taken back in [adoptReturned]. Starting a second stream here, before the first was handed back,
     * made the same channel play twice.
     */
    fun resume() {
        visible = true
        if (handedOff) return
        channel?.let { if (player == null) play(it) }
    }

    /**
     * The screen is fully resumed (onResume), which is always after the full-screen player has paused and offered its
     * stream back. Take it; if it never came back (the player was closed another way), start the channel again.
     */
    fun adoptReturned() {
        if (!handedOff) {
            // Nobody here handed a stream over, so one offered by a closing full screen is unclaimed: stop it now.
            SharedStream.takeAny()?.first?.release()
            return
        }
        handedOff = false
        val back = SharedStream.takeAny()
        if (back != null) {
            val (exo, shown) = back
            starting?.cancel()
            channel = shown
            retries = 0; failures = 0
            address = app.xtrmeplayer.net.LiveStreams.url(AppPrefs(context), client(), shown.id)
            attach(exo)
            PlayerFactory.revive(exo)
            hint.visibility = View.GONE
            onAdopted?.invoke(shown)
        } else channel?.let { if (player == null) play(it) }
    }

    /** Going full screen: pass the running stream on. It keeps playing; only the window it is drawn in changes. */
    fun handOff() {
        val exo = player
        val shown = channel
        if (exo == null || shown == null) return
        starting?.cancel()
        view.removeCallbacks(retry)
        exo.removeListener(listener)
        view.player = null
        player = null
        handedOff = true
        SharedStream.offer(exo, shown)
    }

    /** The screen is hidden (onStop): free the connection, and open nothing until [resume]. */
    fun stop() {
        visible = false
        release()
    }

    /** Free the connection but remember the channel. */
    fun release() {
        starting?.cancel()
        view.removeCallbacks(retry)
        view.player = null
        player?.release()
        player = null
    }

    /** The screen is going away for good: stop what is still pending so nothing runs against a closed screen. */
    fun destroy() {
        release()
        scope.cancel()
    }

    /** Free the connection and forget the channel (leaving Live TV). */
    fun forget() {
        release()
        handedOff = false
        channel = null
        hint.setText(DEFAULT_HINT)
        hint.visibility = View.VISIBLE
    }

    private fun create(): ExoPlayer {
        val userAgent = CredentialStore(context).load().userAgent
        return PlayerFactory.build(context.applicationContext, userAgent, live = true).also { attach(it) }
    }

    private fun attach(exo: ExoPlayer) {
        player = exo
        view.player = exo
        view.useController = false
        exo.addListener(listener)
        PlayerFactory.refit(view, exo)
    }

    private companion object {
        const val MAX_RETRIES = 3
        val DEFAULT_HINT = app.xtrmeplayer.R.string.mini_hint
    }
}
