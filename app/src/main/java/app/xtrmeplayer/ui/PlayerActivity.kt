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
import kotlinx.coroutines.delay
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.Catchup
import app.xtrmeplayer.data.KeyAction
import app.xtrmeplayer.data.KeyContext
import app.xtrmeplayer.data.KeyMapStore
import app.xtrmeplayer.data.WatchProgress
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.R
import app.xtrmeplayer.data.EpgRepository
import coil.load
import app.xtrmeplayer.databinding.ActivityPlayerBinding
import app.xtrmeplayer.net.LiveStreams
import app.xtrmeplayer.net.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerActivity : ThemedActivity() {
    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private val db by lazy { PlayerDb.get(this) }
    /** Group names by id, shown beside the channel name in the bar. Filled in a moment after the screen opens. */
    private var groupNames: Map<String, String> = emptyMap()
    private fun showGroup(channel: Channel) { binding.channelGroup.text = groupNames[channel.categoryId].orEmpty() }
    private val epg by lazy { EpgRepository.get(this) }
    private val client by lazy { XtreamClient(CredentialStore(this).load()) }

    /** The list the user opened the player from; channel up/down zaps inside it, never outside. */
    private var channels = listOf<Channel>()
    private var position = 0
    private var currentUrl: String? = null
    private var currentLive = false
    private var retries = 0
    private var epgJob: Job? = null
    // Watch tracking for movies and episodes (not live TV, not catch-up replays).
    private var watchKey: String? = null
    private var watchTitle = ""
    private var watchSeries = ""
    private var startPositionMs = 0L
    private val saveTick = object : Runnable {
        override fun run() { saveWatch(); binding.playerView.postDelayed(this, 15_000) }
    }
    // Trakt: tell it what is being watched (only when an account is linked).
    private var traktRef: app.xtrmeplayer.data.MediaRef? = null
    private var traktStarted = false
    private val trakt by lazy { app.xtrmeplayer.data.TraktClient(app.xtrmeplayer.data.TraktStore(this)) }
    private val retryPlayback: Runnable = Runnable {
        val exo = player ?: return@Runnable
        if (behindSince > 0) return@Runnable // paused by the user: resume() starts it again
        val channel = channels.getOrNull(position)
        if (currentLive && channel != null) {
            if (failures == 2) LiveStreams.tryOther(client, channel.id) // twice in a row: perhaps it only works as HLS
            val address = LiveStreams.url(AppPrefs(this), client, channel.id)
            if (address != currentUrl) { play(address, true); return@Runnable }
        }
        behindSince = 0; behindMs = 0
        PlayerFactory.restart(exo)
    }
    /** Errors in a row (a connection the provider merely closed does not count). */
    private var failures = 0
    /** Live TV was paused: since when (0 = it is not paused now), and how far behind the broadcast it is. */
    private var behindSince = 0L
    private var behindMs = 0L
    /** Between onStart and onStop. A list that finishes loading, or a typed channel number, must not start playing after Home. */
    private var started = false

    // After switching channels the decoder sometimes fails to start the picture: the sound plays, the screen stays blank,
    // and it stays that way. If no picture has appeared a few seconds after a live stream is ready, start the player afresh.
    private var frameSeen = false
    private var recoveries = 0
    private val checkPicture = Runnable {
        val exo = player ?: return@Runnable
        // A radio channel has no picture to wait for.
        val hasVideo = exo.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO)
        if (currentLive && !frameSeen && hasVideo && exo.playbackState == Player.STATE_READY && recoveries < 2) {
            recoveries++
            app.xtrmeplayer.data.CrashLog.note(this, "No picture after switching channel (sound only): restarting the player ($recoveries of 2)")
            exo.removeListener(playerListener)
            binding.playerView.player = null
            exo.release()
            player = null
            currentUrl?.let { play(it, true) }
        }
    }
    private val numberEntry by lazy {
        NumberEntry.onMainThread(
            onShow = { binding.channelTitle.text = "Channel $it"; showOverlay() },
            onCommit = { n -> tuneByNumber(n) },
            onRecall = { recall() },
            maxDigits = { NumberEntry.digitsFor(channels) },
        )
    }
    private val hideOverlay: Runnable = Runnable { binding.channelOverlay.visibility = View.GONE; closeOverlayOnBack.isEnabled = false }
    // Back while the channel bar is showing only removes the bar; the next Back leaves full screen.
    private val closeOverlayOnBack: androidx.activity.OnBackPressedCallback = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { binding.channelOverlay.removeCallbacks(hideOverlay); hideOverlay.run() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        closeSmallWindow() // the one playing in a small window, if any: this screen takes over
        current = java.lang.ref.WeakReference(this)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // The player has nothing to type into. Keep the keyboard service out of this window so it can never
        // sit in front of the arrow keys that change channel.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowInsetsControllerCompat(window, binding.root).apply {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        restoredChannel = savedInstanceState?.getString(STATE_CHANNEL)
        // Hold the grow-from-the-mini-window animation until the picture is attached, but never for long.
        onBackPressedDispatcher.addCallback(this, closeOverlayOnBack)
        postponeEnterTransition()
        binding.root.postDelayed({ startPostponedEnterTransition() }, 600)
        lifecycleScope.launch {
            groupNames = withContext(Dispatchers.IO) { db.categories("live").associate { it.id to it.name } }
            channels.getOrNull(position)?.let(::showGroup)
        }
        lifecycleScope.launch { loadSource(savedInstanceState != null) }
        watchStreams()
    }

    /** The channel that was on when Android closed this screen; it can be another one than the screen was opened with. */
    private var restoredChannel: String? = null

    override val fullBleed get() = true

    private suspend fun loadSource(restored: Boolean) {
        val channelId = restoredChannel ?: intent.getStringExtra(EXTRA_CHANNEL)
        if (channelId != null) {
            val categoryId = intent.getStringExtra(EXTRA_CATEGORY) ?: "*"
            val favourites = intent.getBooleanExtra(EXTRA_FAVOURITES, false)
            val hideAdult = AppPrefs(this).hideAdult
            val only = intent.getStringArrayExtra(EXTRA_LIST)
            val list = withContext(Dispatchers.IO) {
                // Opened from a search: Up/Down walk the search results, not the whole lineup.
                val all = if (only != null) only.mapNotNull { db.channel(it) } else db.channels(categoryId, favourites, hideAdult)
                // Up/Down skip hidden channels, unless a hidden one is what was opened.
                val group = AppPrefs(this@PlayerActivity).visibleChannels(all).takeIf { shown -> only == null && shown.any { it.id == channelId } } ?: all
                // The requested channel is always playable even if a filter would hide it from the list.
                if (group.any { it.id == channelId }) group else listOfNotNull(db.channel(channelId)) + group
            }
            // A home screen tile or a link can name a channel the provider has dropped. Playing some other channel instead is worse.
            val index = list.indexOfFirst { it.id == channelId }
            if (index < 0) {
                Toast.makeText(this, "This channel is no longer in the list", Toast.LENGTH_LONG).show()
                finish(); return
            }
            channels = list
            position = index
            // Live TV has nothing to pause or seek; the player's own control bar only sat on the picture and dimmed it.
            binding.playerView.useController = false
            // Coming from the mini player on this channel: take over its stream instead of opening it again.
            val offered = if (!restored && started) SharedStream.take(channelId) else null
            if (offered != null) { attach(offered); PlayerFactory.revive(offered) }
            playChannel(position, adopted = offered != null)
            binding.playerView.post { startPostponedEnterTransition() }
        } else {
            var title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
            watchKey = intent.getStringExtra(EXTRA_WATCH_KEY)
            watchSeries = intent.getStringExtra(EXTRA_SERIES_ID).orEmpty()
            val url = intent.getStringExtra(EXTRA_EPISODE_URL) ?: intent.getStringExtra(EXTRA_MOVIE)?.let { id ->
                withContext(Dispatchers.IO) { db.mediaItem("movies", id) }?.let { watchKey = "movie:${it.id}"; title = it.name; client.movieUrl(it.id, it.extension) }
            }
            watchTitle = title
            // Adult titles are never reported to Trakt, whatever the hide-adult setting says.
            val adultTitle = withContext(Dispatchers.IO) {
                when {
                    intent.hasExtra(EXTRA_MOVIE) -> db.mediaItem("movies", intent.getStringExtra(EXTRA_MOVIE).orEmpty())?.adult == true
                    watchSeries.isNotBlank() -> db.mediaItem("series", watchSeries)?.adult == true
                    else -> false
                }
            }
            if (!adultTitle && app.xtrmeplayer.data.TraktStore(this).load().linked) {
                val show = intent.getStringExtra(EXTRA_SHOW).orEmpty()
                traktRef = when {
                    show.isNotBlank() -> app.xtrmeplayer.data.MediaRef(false, app.xtrmeplayer.data.TraktTitle.clean(show).first,
                        season = intent.getIntExtra(EXTRA_SEASON, 0), episode = intent.getIntExtra(EXTRA_EPISODE_NUMBER, 0))
                    intent.hasExtra(EXTRA_MOVIE) -> app.xtrmeplayer.data.TraktTitle.clean(title).let { (name, year) -> app.xtrmeplayer.data.MediaRef(true, name, year) }
                    else -> null
                }
            }
            // Pick up where it stopped.
            val saved = watchKey?.let { key -> withContext(Dispatchers.IO) { db.watch(key) } }
            startPositionMs = if (intent.getBooleanExtra(EXTRA_FROM_START, false)) 0 else WatchProgress.resumePoint(saved)
            if (startPositionMs > 0) Toast.makeText(this, "Resuming from ${WatchProgress.clock(startPositionMs)}", Toast.LENGTH_SHORT).show()
            binding.playerView.findViewById<android.widget.TextView>(R.id.barTitle)?.text = title
            if (url == null) { finish(); return }
            play(url, false)
            binding.playerView.post { startPostponedEnterTransition() }
        }
    }

    /**
     * A media session makes Android send the media buttons of a Bluetooth headset (play/pause, next, previous) and of
     * other remotes to this screen; without one they go nowhere.
     */
    private var session: android.media.session.MediaSession? = null

    private fun startSession() {
        if (session != null) return
        val s = android.media.session.MediaSession(this, "XtrmePlayer")
        s.setCallback(object : android.media.session.MediaSession.Callback() {
            override fun onPlay() = resume()
            override fun onPause() = pause()
            override fun onStop() = pause()
            override fun onSkipToNext() { if (currentLive) playChannel(position + 1) else seek(1) }
            override fun onSkipToPrevious() { if (currentLive) playChannel(position - 1) else seek(-1) }
            override fun onFastForward() { if (!currentLive) seek(1) }
            override fun onRewind() { if (!currentLive) seek(-1) }
        })
        s.isActive = true
        session = s
        publishPlaybackState()
    }

    private fun publishPlaybackState() {
        val s = session ?: return
        val playing = player?.isPlaying == true || player?.playWhenReady == true
        val actions = android.media.session.PlaybackState.ACTION_PLAY or android.media.session.PlaybackState.ACTION_PAUSE or
            android.media.session.PlaybackState.ACTION_PLAY_PAUSE or android.media.session.PlaybackState.ACTION_STOP or
            android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT or android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            android.media.session.PlaybackState.ACTION_FAST_FORWARD or android.media.session.PlaybackState.ACTION_REWIND
        s.setPlaybackState(android.media.session.PlaybackState.Builder().setActions(actions)
            .setState(if (playing) android.media.session.PlaybackState.STATE_PLAYING else android.media.session.PlaybackState.STATE_PAUSED,
                player?.currentPosition ?: 0L, if (playing) 1f else 0f).build())
    }

    private fun stopSession() { session?.let { it.isActive = false; it.release() }; session = null }

    override fun onStart() {
        super.onStart()
        started = true
        startSession()
        // The player is released in onStop; rebuild and resume after Home / app switching.
        if (player == null && (channels.isNotEmpty() || currentUrl != null)) {
            currentUrl?.let { play(it, currentLive) }
        }
    }

    private fun retryLater() {
        retries++
        binding.playerView.removeCallbacks(retryPlayback)
        binding.playerView.postDelayed(retryPlayback, 1500L * retries)
    }

    private val playerListener = object : Player.Listener {
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) = refreshStreamInfo()
                override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) = refreshStreamInfo()
                override fun onRenderedFirstFrame() { frameSeen = true; recoveries = 0 }
                override fun onIsPlayingChanged(isPlaying: Boolean) = publishPlaybackState()
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) { retries = 0; failures = 0 }
                    if (state == Player.STATE_READY && !traktStarted) { traktStarted = true; scrobble("start") }
                    // A live channel never ends: the provider closed the connection, and the picture would stay frozen.
                    if (state == Player.STATE_ENDED && currentLive && retries < MAX_RETRIES) retryLater()
                    if (state == Player.STATE_ENDED && !currentLive) { saveWatch(); finishTrakt(); onEnded() }
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (traktStarted) scrobble(if (playWhenReady) "start" else "pause")
                }
                override fun onPlayerError(error: PlaybackException) {
                    // Live streams drop now and then; try again a few times before bothering the user.
                    failures++
                    if (currentLive && retries < MAX_RETRIES) retryLater() else {
                        if (currentLive) channels.getOrNull(position)?.let { LiveStreams.forget(client, it.id) }
                        Toast.makeText(this@PlayerActivity, "Playback failed: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
                    }
                }
    }

    /** [vod] is a movie or episode: those use the buffering chosen in Settings. Live TV always uses the player's default. */
    private fun ensurePlayer(vod: Boolean = false): ExoPlayer {
        player?.let { return it }
        val buffer = if (vod) AppPrefs(this).vodBuffer else app.xtrmeplayer.data.BufferMode.NORMAL
        return PlayerFactory.build(applicationContext, client.credentials.userAgent, buffer, live = !vod).also { attach(it) }
    }

    /** Uses [exo] for the picture: a fresh player, or the stream the mini player handed over. */
    private fun attach(exo: ExoPlayer) {
        player = exo
        binding.playerView.player = exo
        binding.playerView.controllerShowTimeoutMs = 4000
        binding.playerView.setControllerVisibilityListener(androidx.media3.ui.PlayerView.ControllerVisibilityListener { visibility ->
            if (visibility == View.VISIBLE) refreshStreamInfo()
        })
        exo.addListener(playerListener)
        PlayerFactory.refit(binding.playerView, exo)
        applyPictureMode()
        TrackMenu.applyPreferences(this, exo)
    }

    private fun applyPictureMode() {
        binding.playerView.resizeMode = when (AppPrefs(this).pictureMode) {
            "zoom" -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            "stretch" -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
    }

    /** "Picture size: Fit" in the options menu; choosing it steps through fit, zoom (fills the screen, crops the edges) and stretch. */
    private fun pictureOption(): Option {
        val prefs = AppPrefs(this)
        val modes = listOf("fit" to "Fit (all of the picture)", "zoom" to "Zoom (fill the screen, crop the edges)", "stretch" to "Stretch (fill, distort)")
        return Option("Picture size: " + modes.first { it.first == prefs.pictureMode }.second.substringBefore(" (")) {
            val next = modes[(modes.indexOfFirst { it.first == prefs.pictureMode } + 1) % modes.size]
            prefs.pictureMode = next.first
            applyPictureMode()
            Toast.makeText(this, "Picture size: " + next.second, Toast.LENGTH_SHORT).show()
        }
    }

    private fun playChannel(index: Int, adopted: Boolean = false) {
        if (channels.isEmpty()) return
        position = (index + channels.size) % channels.size
        val channel = channels[position]
        android.util.Log.i("PlayerActivity", "playing channel ${channel.id} (${channel.name}) at $position of ${channels.size}")
        retries = 0; failures = 0
        recoveries = 0
        AppPrefs(this).noteChannel(channel)
        val address = LiveStreams.url(AppPrefs(this), client, channel.id)
        if (adopted) { currentUrl = address; currentLive = true; behindSince = 0; behindMs = 0 } else play(address, true)
        binding.channelTitle.text = (if (channel.number > 0) "${channel.number}  " else "") + channel.name
        showGroup(channel)
        val badge = Catchup.badge(channel)
        binding.channelCatchup.text = if (badge != null) "Catch-up $badge" else ""
        binding.channelCatchup.visibility = if (badge != null) View.VISIBLE else View.GONE
        binding.programmeTitle.text = ""
        binding.nextTitle.text = ""
        binding.programmeProgress.visibility = View.INVISIBLE
        binding.channelLogo.load(channel.logo) { placeholder(R.drawable.logo_tile); error(R.drawable.logo_tile) }
        showOverlay()
        showProgramme(channel)
    }

    /** Tune a channel that may not be in the list the player was opened from: the whole lineup then becomes the list. */
    private fun tune(channel: Channel) {
        val index = channels.indexOfFirst { it.id == channel.id }
        if (index >= 0) { playChannel(index); return }
        lifecycleScope.launch {
            val all = withContext(Dispatchers.IO) { AppPrefs(this@PlayerActivity).let { it.visibleChannels(db.channels("*", false, it.hideAdult)) } }
            channels = if (all.any { it.id == channel.id }) all else listOf(channel) + all
            playChannel(channels.indexOfFirst { it.id == channel.id }.coerceAtLeast(0))
        }
    }

    private fun tuneByNumber(number: Int) {
        lifecycleScope.launch {
            val found = channels.firstOrNull { it.number == number }
                ?: withContext(Dispatchers.IO) { db.channels("*", false, AppPrefs(this@PlayerActivity).hideAdult).firstOrNull { it.number == number } }
            if (found != null) tune(found) else {
                Toast.makeText(this@PlayerActivity, "No channel $number", Toast.LENGTH_SHORT).show()
                channels.getOrNull(position)?.let { playChannelTitle(it) }
            }
        }
    }

    private fun playChannelTitle(channel: Channel) {
        binding.channelTitle.text = (if (channel.number > 0) "${channel.number}  " else "") + channel.name
        showGroup(channel)
    }

    private fun toggleFavourite() {
        val channel = channels.getOrNull(position) ?: return
        lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) { db.toggleFavourite(channel.id) }
            Toast.makeText(this@PlayerActivity, if (added) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
        }
    }

    /** The options (context) menu: subtitles and audio first, then what fits what is playing; Settings and the rest are added at the end. */
    private fun openOptions() {
        val tracks = (player?.let { TrackMenu.options(this, it) } ?: emptyList()) + pictureOption()
        if (!currentLive) {
            // A movie, an episode or a catch-up programme.
            showOptions(this, watchTitle.ifBlank { "Now playing" }, tracks + listOf(
                Option("Start from the beginning") { player?.seekTo(0); player?.playWhenReady = true },
            ) + (if (watchKey?.startsWith("episode:") == true) listOf(Option("Next episode") { goToNextEpisode() }) else emptyList()) + listOf(
                Option("Show progress and stream info") { binding.playerView.showController() },
            ))
            return
        }
        val channel = channels.getOrNull(position) ?: return
        lifecycleScope.launch {
            // On a channel with a catch-up archive, the programme on now can be watched from its start.
            val now = System.currentTimeMillis()
            val current = if (channel.archive) epg.nowNext(channel, now).firstOrNull { it.start <= now && it.stop > now } else null
            val fromStart = if (current != null && Catchup.canReplay(channel, current, now))
                listOf(Option("Start this programme from the beginning") {
                    // Free this screen's stream first: the catch-up opens its own full-screen player.
                    playCatchup(channel, current) { binding.playerView.player = null; player?.release(); player = null; finish() }
                }) else emptyList()
            showOptions(this@PlayerActivity, channel.name, tracks + pauseOptions() + fromStart + listOf(
                Option("Show channel and stream info") { showProgramme(channel); showOverlay() },
                Option("Add or remove favourite") { toggleFavourite() },
                Option("Other versions of this channel") { startActivity(SearchActivity.intent(this@PlayerActivity, app.xtrmeplayer.data.ChannelName.base(channel.name))) },
            ))
        }
    }

    // ------------------------------------------------------------------ pausing live TV

    private fun pause() {
        val exo = player ?: return
        if (!exo.playWhenReady) return
        exo.pause()
        if (currentLive) {
            behindSince = android.os.SystemClock.elapsedRealtime()
            Toast.makeText(this, "Paused. Live TV carries on from here.", Toast.LENGTH_SHORT).show()
        }
        publishPlaybackState()
    }

    private fun resume() {
        val exo = player ?: return
        if (behindSince > 0) { behindMs += android.os.SystemClock.elapsedRealtime() - behindSince; behindSince = 0 }
        // Nothing left to carry on with (the stream failed while it was paused): back to what is on now.
        if (currentLive && (exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED)) { behindMs = 0; PlayerFactory.restart(exo) } else exo.play()
        publishPlaybackState()
    }

    private fun pauseOptions(): List<Option> = buildList {
        val exo = player ?: return@buildList
        add(if (exo.playWhenReady) Option("Pause live TV") { pause() } else Option("Carry on watching") { resume() })
        if (behindMs > 5_000 || behindSince > 0) add(Option("Back to live") { behindSince = 0; behindMs = 0; PlayerFactory.restart(exo) })
    }

    // ------------------------------------------------------------------ the end of a movie or episode

    private var nextDialog: androidx.appcompat.app.AlertDialog? = null

    /** A film, a replay or the last episode closes the player; after an episode the next one starts, unless it is stopped. */
    private fun onEnded() {
        lifecycleScope.launch {
            val next = if (AppPrefs(this@PlayerActivity).autoplayNext) nextEpisode() else null
            if (next == null) { finish(); return@launch }
            var left = 10
            fun message() = "S${next.season} E${next.number}  ${next.title}\n\nStarts in $left seconds"
            val dialog = androidx.appcompat.app.AlertDialog.Builder(this@PlayerActivity).setTitle("Next episode").setMessage(message())
                .setPositiveButton("Play now") { _, _ -> left = 0 }
                .setNegativeButton("Close") { _, _ -> finish() }
                .setOnCancelListener { finish() }.show()
            nextDialog = dialog
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.requestFocus()
            while (left > 0) {
                delay(1000)
                if (isFinishing) return@launch
                left--
                if (left > 0) dialog.setMessage(message())
            }
            dialog.dismiss(); nextDialog = null
            playEpisode(next)
        }
    }

    private suspend fun nextEpisode(): app.xtrmeplayer.data.Episode? {
        val id = watchKey?.takeIf { it.startsWith("episode:") }?.substringAfter(':') ?: return null
        val series = watchSeries.ifBlank { return null }
        return withContext(Dispatchers.IO) { app.xtrmeplayer.data.WatchProgress.after(db.episodes(series), id) }
    }

    private fun goToNextEpisode() {
        lifecycleScope.launch {
            val next = nextEpisode()
            if (next == null) Toast.makeText(this@PlayerActivity, "This is the last episode", Toast.LENGTH_SHORT).show() else playEpisode(next)
        }
    }

    private suspend fun playEpisode(episode: app.xtrmeplayer.data.Episode) {
        saveWatch(); finishTrakt()
        traktRef = null
        setIntent(episodeIntent(this, client.episodeUrl(episode.id, episode.extension), "S${episode.season} E${episode.number}  ${episode.title}",
            "episode:${episode.id}", watchSeries, intent.getStringExtra(EXTRA_SHOW).orEmpty(), episode.season, episode.number))
        loadSource(false)
    }

    // ------------------------------------------------------------------ touch

    /**
     * Live TV: tap for the channel bar, swipe up or down for the next or previous channel, hold for the options.
     * Movies: tap shows the controls (the player's own), tapping twice on the left or right side seeks, holding opens the options.
     */
    private val gestures by lazy {
        android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            private fun onControls(e: android.view.MotionEvent) = !currentLive && binding.playerView.isControllerFullyVisible && e.y > binding.root.height * 0.7f
            override fun onDown(e: android.view.MotionEvent) = true
            override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                if (!currentLive) return false
                if (binding.channelOverlay.visibility == View.VISIBLE) { binding.channelOverlay.removeCallbacks(hideOverlay); hideOverlay.run() }
                else { channels.getOrNull(position)?.let(::showProgramme); showOverlay() }
                return true
            }
            override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                if (currentLive) { if (player?.playWhenReady == true) pause() else resume(); return true }
                if (onControls(e)) return false
                seek(if (e.x > binding.root.width / 2) 1 else -1); return true
            }
            override fun onLongPress(e: android.view.MotionEvent) { if (!onControls(e)) openOptions() }
            override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
                val travelled = e2.y - (e1?.y ?: return false)
                if (!currentLive || kotlin.math.abs(vy) < kotlin.math.abs(vx) || kotlin.math.abs(travelled) < binding.root.height * 0.15f) return false
                // A swipe from the very edge is the system's: it shows the status or navigation bar.
                if (e1.y < binding.root.height * 0.08f || e1.y > binding.root.height * 0.92f) return false
                playChannel(position + if (travelled < 0) 1 else -1); return true
            }
        })
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        gestures.onTouchEvent(event)
        return super.dispatchTouchEvent(event)
    }

    // ------------------------------------------------------------------ picture in picture

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val exo = player ?: return
        if (!hasTouch || !AppPrefs(this).pictureInPicture || isFinishing || !exo.playWhenReady || exo.playbackState == Player.STATE_IDLE) return
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val size = exo.videoSize
        // Android refuses shapes wider than 2.39:1 or narrower than 1:2.39.
        val shape = if (size.width > 0 && size.height > 0 && size.width.toFloat() / size.height in 0.42f..2.39f) android.util.Rational(size.width, size.height) else android.util.Rational(16, 9)
        try { enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().setAspectRatio(shape).build()) } catch (_: IllegalStateException) { }
    }

    override fun onPictureInPictureModeChanged(inSmallWindow: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inSmallWindow, newConfig)
        if (inSmallWindow) { binding.channelOverlay.removeCallbacks(hideOverlay); hideOverlay.run(); binding.playerView.hideController(); nextDialog?.dismiss() }
        if (!currentLive) binding.playerView.useController = !inSmallWindow
    }

    /** 0: back to the channel watched before this one. */
    private fun recall() {
        val id = AppPrefs(this).previousChannelId
        if (id.isBlank()) { Toast.makeText(this, "No previous channel", Toast.LENGTH_SHORT).show(); return }
        lifecycleScope.launch {
            val channel = channels.firstOrNull { it.id == id } ?: withContext(Dispatchers.IO) { db.channel(id) }
            if (channel != null) tune(channel)
        }
    }

    private fun showProgramme(channel: Channel) {
        epgJob?.cancel()
        epgJob = lifecycleScope.launch {
            val now = System.currentTimeMillis()
            val listing = withContext(Dispatchers.IO) {
                epg.nowNext(channel, now).ifEmpty { epg.schedule(channel, now, now + 6 * 60 * 60_000L).take(2) }
            }
            val current = listing.firstOrNull()
            binding.programmeTitle.text = current?.let { "${time(it.start)}  ${it.title}" } ?: "No programme information"
            binding.programmeProgress.visibility = if (current != null && current.start <= now) View.VISIBLE else View.INVISIBLE
            current?.let { binding.programmeProgress.progress = progressPercent(it, now) }
            binding.nextTitle.text = listing.getOrNull(1)?.let { "Next  ${time(it.start)}  ${it.title}" } ?: ""
        }
    }

    /** Resolution, codecs, bitrate and dropped frames, on the live info bar and the movie control bar. */
    /** "Streams 1 of 2", shown only when the connection test has passed; refreshed about once a minute while this screen is open. */
    private var streamsText = ""
    private fun watchStreams() {
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                // Providers keep counting a stream they were told is closed for a while, so a count read right after
                // switching channel is too high. Read again after 6 and 20 seconds, then once a minute.
                var round = 0
                while (true) {
                    streamsText = withContext(Dispatchers.IO) { app.xtrmeplayer.data.ConnectionGate.streams(this@PlayerActivity) }.orEmpty()
                    refreshStreamInfo()
                    delay(when (round++) { 0 -> 6_000L; 1 -> 14_000L; else -> 60_000L })
                }
            }
        }
    }

    private fun refreshStreamInfo() {
        val exo = player ?: return
        val video = exo.videoFormat
        val audio = exo.audioFormat
        exo.videoDecoderCounters?.ensureUpdated()
        val text = app.xtrmeplayer.data.StreamInfo.describe(
            video?.width ?: 0, video?.height ?: 0, video?.frameRate ?: -1f, video?.sampleMimeType,
            video?.let { if (it.averageBitrate > 0) it.averageBitrate else it.bitrate } ?: -1,
            audio?.sampleMimeType, audio?.channelCount ?: -1, exo.videoDecoderCounters?.droppedBufferCount ?: 0,
        )
        val shown = if (streamsText.isBlank()) text else "$text  \u00B7  $streamsText"
        binding.streamInfo.text = shown
        binding.playerView.findViewById<android.widget.TextView>(R.id.barInfo)?.text = shown
    }

    private fun showOverlay() {
        refreshStreamInfo()
        binding.channelOverlay.visibility = View.VISIBLE
        closeOverlayOnBack.isEnabled = currentLive
        binding.channelOverlay.removeCallbacks(hideOverlay)
        binding.channelOverlay.postDelayed(hideOverlay, 5000)
    }

    private fun play(url: String, live: Boolean) {
        currentUrl = url
        currentLive = live
        if (!started) return // onStart picks it up from here
        frameSeen = false
        binding.playerView.removeCallbacks(retryPlayback) // still for the channel before this one
        binding.playerView.removeCallbacks(checkPicture)
        if (live) binding.playerView.postDelayed(checkPicture, 6_000)
        behindSince = 0; behindMs = 0
        PlayerFactory.load(ensurePlayer(vod = !live), url, live, if (live) 0 else startPositionMs)
        binding.playerView.removeCallbacks(saveTick)
        if (!live && watchKey != null) binding.playerView.postDelayed(saveTick, 15_000)
    }

    /** One scrobble event (start, pause or stop) with how far along it is. Failures are ignored: Trakt is a nicety. */
    private fun scrobble(action: String) {
        val ref = traktRef ?: return
        val p = player ?: return
        val duration = p.duration.takeIf { it > 0 } ?: return
        val progress = p.currentPosition * 100.0 / duration
        val trakt = trakt
        background.launch { try { trakt.scrobble(action, ref, progress) } catch (_: Exception) { } }
    }

    /** Leaving or finishing: a final stop, and past 80% the cache gets the tick straight away. */
    private fun finishTrakt() {
        val ref = traktRef ?: return
        if (!traktStarted) return
        scrobble("stop")
        traktStarted = false
        val p = player ?: return
        val duration = p.duration.takeIf { it > 0 } ?: return
        if (p.currentPosition * 100.0 / duration >= 80) {
            val context = applicationContext
            background.launch {
                val cache = app.xtrmeplayer.data.TraktCache(context)
                cache.save(cache.load().also { it.mark(ref) })
            }
        }
    }

    /** Remembers how far the movie or episode has played, so it resumes there and shows as watched when finished. */
    private fun saveWatch() {
        val p = player ?: return
        if (currentLive) return
        val duration = p.duration.takeIf { it > 0 } ?: return
        val position = p.currentPosition
        startPositionMs = if (WatchProgress.finished(position, duration)) 0 else position
        // A catch-up programme is not remembered, but does carry on from here after Home.
        val key = watchKey ?: return
        val title = watchTitle; val series = watchSeries
        val db = db; val context = applicationContext
        background.launch {
            db.saveWatch(key, title, position, duration, series)
            app.xtrmeplayer.data.WatchNext.update(context, key, title, position, duration, series)
        }
    }

    private var seekStreak = 0
    private var lastSeekAt = 0L
    private var seekToast: Toast? = null

    /** Movies and episodes: left/right seek, and the step grows the faster you tap (10s, 30s, 1m, 5m, 10m). */
    private fun seek(direction: Int) {
        val p = player ?: return
        val now = android.os.SystemClock.uptimeMillis()
        seekStreak = if (now - lastSeekAt < 1200) seekStreak + 1 else 0
        lastSeekAt = now
        val step = longArrayOf(10, 30, 60, 300, 600)[minOf(seekStreak / 2, 4)] * 1000L
        val duration = if (p.duration > 0) p.duration else Long.MAX_VALUE
        val target = (p.currentPosition + direction * step).coerceIn(0, (duration - 1000).coerceAtLeast(0))
        p.seekTo(target)
        fun fmt(ms: Long) = "%d:%02d:%02d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60)
        seekToast?.cancel()
        seekToast = Toast.makeText(this, (if (direction > 0) "\u25B6\u25B6 " else "\u25C0\u25C0 ") + fmt(target) +
            (if (p.duration > 0) " / " + fmt(p.duration) else ""), Toast.LENGTH_SHORT).also { it.show() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // The subtitles button (or whatever is set in Remote keys) opens the options menu, which starts with the subtitle and
        // audio choices; so does Menu while watching a movie or episode (live TV handles Menu further down).
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val action = KeyMapStore.get(this).resolve(KeyContext.PLAYER, event.keyCode)
            if (action == KeyAction.SUBTITLES || (action == KeyAction.PLAYER_OPTIONS && !currentLive)) { openOptions(); return true }
        }
        // Holding OK opens the options menu, like the subtitles key. (The first repeat of the held key.)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 1 &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)) { openOptions(); return true }
        if (event.action == KeyEvent.ACTION_DOWN) {
            android.util.Log.i("PlayerActivity", "key ${KeyEvent.keyCodeToString(event.keyCode)} repeat=${event.repeatCount} live=$currentLive position=$position of ${channels.size}")
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val exo = player
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK ->
                    if (exo != null) { if (exo.playWhenReady) pause() else resume(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { resume(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { pause(); return true }
            }
        }
        if (!currentLive && event.action == KeyEvent.ACTION_DOWN) {
            // While the on-screen controls are up, left/right move between their buttons (subtitles, audio, settings).
            val dpadSeeks = !binding.playerView.isControllerFullyVisible
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_NEXT -> if (watchKey?.startsWith("episode:") == true) { goToNextEpisode(); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> { seek(1); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> { seek(-1); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (dpadSeeks) { seek(1); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> if (dpadSeeks) { seek(-1); return true }
            }
        }
        if (currentLive && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val digit = NumberEntry.digitOf(event.keyCode)
            if (digit >= 0) { numberEntry.digit(digit); return true }
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> { playChannel(position - 1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { playChannel(position + 1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    // Paused, by the user or because another app took the sound: OK carries on.
                    if (player?.playWhenReady == false) resume()
                    channels.getOrNull(position)?.let { showProgramme(it) }
                    showOverlay()
                }
            }
            // The other keys are whatever is set in Settings > Remote keys.
            when (KeyMapStore.get(this).resolve(KeyContext.PLAYER, event.keyCode)) {
                KeyAction.CHANNEL_UP -> { playChannel(position - 1); return true }
                KeyAction.CHANNEL_DOWN -> { playChannel(position + 1); return true }
                KeyAction.PLAYER_RECALL -> { recall(); return true }
                KeyAction.INFO -> { channels.getOrNull(position)?.let { showProgramme(it) }; showOverlay(); return true }
                KeyAction.PLAYER_FAVOURITE -> { toggleFavourite(); return true }
                KeyAction.PLAYER_OPTIONS -> { openOptions(); return true }
                else -> {}
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (currentLive) outState.putString(STATE_CHANNEL, channels.getOrNull(position)?.id)
    }

    override fun onPause() {
        super.onPause()
        // Leaving with Back: give the live stream back to the screen underneath, which keeps playing it in its mini player.
        val exo = player
        val channel = channels.getOrNull(position)
        if (isFinishing && currentLive && exo != null && channel != null) {
            binding.playerView.removeCallbacks(retryPlayback)
            exo.removeListener(playerListener)
            binding.playerView.player = null
            player = null
            SharedStream.offer(exo, channel)
        } else if (isFinishing && !currentLive && exo != null) {
            // Catch-up / VOD: stop now, not in onStop, which runs after the screen underneath has started live again.
            saveWatch(); finishTrakt()
            binding.playerView.removeCallbacks(saveTick); binding.playerView.removeCallbacks(retryPlayback)
            binding.playerView.player = null
            exo.release(); player = null
        }
    }

    override fun onStop() {
        super.onStop()
        started = false
        stopSession()
        app.xtrmeplayer.data.HomeRows.refreshAsync(this)
        saveWatch()
        finishTrakt()
        binding.playerView.removeCallbacks(saveTick)
        binding.playerView.removeCallbacks(retryPlayback)
        binding.playerView.player = null
        player?.release()
        player = null
    }

    override fun onDestroy() {
        nextDialog?.dismiss()
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    companion object {
        private var current: java.lang.ref.WeakReference<PlayerActivity>? = null
        /** Ends playback in a small window, so another screen can use the provider's connection. */
        fun closeSmallWindow() {
            val small = current?.get()?.takeIf { it.isInPictureInPictureMode } ?: return
            // Release now, not in onStop, which comes after the next screen has opened its stream.
            small.saveWatch(); small.finishTrakt()
            small.binding.playerView.player = null
            small.player?.release(); small.player = null
            small.finish()
        }
        private const val MAX_RETRIES = 3
        private const val STATE_CHANNEL = "state_channel"
        /**
         * Saving the position and telling Trakt happen as the screen closes, so they must not be cancelled with it. One at a
         * time, in order: "stop" never overtakes "start", and the last position saved is the last one watched.
         */
        private val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_CATEGORY = "category"
        const val EXTRA_FAVOURITES = "favourites"
        const val EXTRA_LIST = "list"
        const val EXTRA_MOVIE = "movie"
        const val EXTRA_FROM_START = "from_start"
        const val EXTRA_EPISODE_URL = "episode_url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_WATCH_KEY = "watch_key"
        const val EXTRA_SERIES_ID = "series_id"
        const val EXTRA_SHOW = "show"
        const val EXTRA_SEASON = "season"
        const val EXTRA_EPISODE_NUMBER = "episode_number"
        fun channelIntent(context: Context, id: String, categoryId: String = "*", favouritesOnly: Boolean = false) =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_CHANNEL, id).putExtra(EXTRA_CATEGORY, categoryId).putExtra(EXTRA_FAVOURITES, favouritesOnly)
        /** A channel opened from a list of channels (search results): channel up/down move through that list. */
        fun channelIntent(context: Context, id: String, among: List<String>) =
            channelIntent(context, id).putExtra(EXTRA_LIST, among.take(500).toTypedArray())
        fun mediaIntent(context: Context, id: String) = Intent(context, PlayerActivity::class.java).putExtra(EXTRA_MOVIE, id)
        fun episodeIntent(
            context: Context, url: String, title: String, watchKey: String? = null, seriesId: String = "",
            show: String = "", season: Int = 0, number: Int = 0,
        ) = Intent(context, PlayerActivity::class.java)
            .putExtra(EXTRA_EPISODE_URL, url).putExtra(EXTRA_TITLE, title)
            .putExtra(EXTRA_WATCH_KEY, watchKey).putExtra(EXTRA_SERIES_ID, seriesId)
            .putExtra(EXTRA_SHOW, show).putExtra(EXTRA_SEASON, season).putExtra(EXTRA_EPISODE_NUMBER, number)
    }
}
