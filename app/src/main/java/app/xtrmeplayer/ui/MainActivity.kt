package app.xtrmeplayer.ui

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.os.SystemClock
import app.xtrmeplayer.data.syncWatched
import app.xtrmeplayer.data.CrashLog
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.xtrmeplayer.R
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.Category
import app.xtrmeplayer.data.EpgRepository
import app.xtrmeplayer.data.Catchup
import app.xtrmeplayer.data.KeyAction
import app.xtrmeplayer.data.KeyContext
import app.xtrmeplayer.data.KeyMapStore
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.Programme
import app.xtrmeplayer.data.WatchProgress
import app.xtrmeplayer.data.ChannelName
import app.xtrmeplayer.data.MediaItem
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.databinding.ActivityMainBinding
import app.xtrmeplayer.work.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ThemedActivity() {
    private lateinit var binding: ActivityMainBinding
    private val db by lazy { PlayerDb.get(this) }
    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var mediaAdapter: MediaAdapter
    private var mode = "live"
    private var categoryId = "*"
    private var categories = listOf<Category>()
    private val prefs by lazy { AppPrefs(this) }
    private lateinit var mini: MiniPlayer
    private lateinit var scheduleAdapter: ProgrammeAdapter
    private var scheduleJob: Job? = null
    private var previewJob: Job? = null
    private var shownChannel: Channel? = null
    private var visibleChannels = listOf<Channel>()
    private val epg by lazy { EpgRepository.get(this) }
    private var itemsJob: Job? = null
    private var syncRunning = false
    private var shownThisSync = false
    private var currentTab = 0
    private var startupPending = false
    // In Live TV the group list is not a permanent column: Left shows it in place of the channel list, and Right, OK or Back bring the channels back.
    private var groupsShown = false
    private var focusItemsWhenLoaded = false
    // Back goes to the main menu (this screen finishes; the menu is below it). The group list's own callback is added after this one, so it wins.
    private val backToMenu = object : androidx.activity.OnBackPressedCallback(true) {
        override fun handleOnBackPressed() { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
    }
    private var scheduleOpen = false
    private var liveRow = 0
    /** The channel row the cursor was on when the programme list opened, so closing it can put the cursor back there. */
    private var scheduleOrigin = -1
    private val closeScheduleOnBack = object : androidx.activity.OnBackPressedCallback(false) { override fun handleOnBackPressed() { hideScheduleList() } }
    private val closeGroupsOnBack = object : androidx.activity.OnBackPressedCallback(false) { override fun handleOnBackPressed() { showChannels() } }
    private val numberEntry by lazy {
        NumberEntry.onMainThread(
            onShow = { binding.liveTitle.text = "Channel $it"; binding.liveSub.text = "Type the number, then wait" },
            onCommit = { n ->
                val found = visibleChannels.firstOrNull { it.number == n }
                if (found != null) tuneTo(found) else {
                    Toast.makeText(this, "No channel $n in this list", Toast.LENGTH_SHORT).show()
                    shownChannel?.let(::showSchedule)
                }
            },
            onRecall = ::recallChannel,
        )
    }
    private val pills by lazy { listOf(binding.tabLive, binding.tabGuide, binding.tabMovies, binding.tabSeries, binding.tabSearch) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        categoryAdapter = CategoryAdapter({
            // OK (or Right) on a group opens that group. On the group that is already open it just goes back to its channels.
            if (mode == "live" && groupsShown && it.id == categoryId) showChannels()
            else {
                selectCategory(it.id)
                if (mode == "live") { focusItemsWhenLoaded = true; showChannels(false) }
            }
        }, ::groupOptions)
        // Back from a list goes to the tab row first; Back again leaves the app. (The group-list callback is added after this one, so it wins.)
        onBackPressedDispatcher.addCallback(this, backToMenu)
        onBackPressedDispatcher.addCallback(this, closeGroupsOnBack)
        onBackPressedDispatcher.addCallback(this, closeScheduleOnBack)
        // The picture beside the list is 16:9 but kept to a little over a third of the panel's height, so the schedule below has room.
        binding.livePanel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val room = binding.livePanel.width - binding.livePanel.paddingLeft - binding.livePanel.paddingRight
            val panelHeight = binding.livePanel.height
            if (room > 0 && panelHeight > 0) {
                val height = minOf(room * 9 / 16, (panelHeight * 0.38).toInt())
                val width = height * 16 / 9
                val params = binding.miniFrame.layoutParams
                if (params.height != height || params.width != width) { params.height = height; params.width = width; binding.miniFrame.layoutParams = params }
            }
        }
        mini = MiniPlayer(this, binding.miniPlayer, binding.miniHint)
        // Back from full screen on another channel (channel up/down there): show that channel's schedule and keep the list in step.
        mini.onAdopted = { channel ->
            shownChannel = channel
            showSchedule(channel)
            visibleChannels.indexOfFirst { it.id == channel.id }.takeIf { it >= 0 }?.let {
                lastItemPos = it
                if (!groupsShown) restoreItemFocus() // the cursor follows the channel that is playing
            }
        }
        when (intent.getStringExtra(EXTRA_SECTION)) {
            "movies" -> { mode = "movies"; currentTab = 2 }
            "series" -> { mode = "series"; currentTab = 3 }
        }
        startupPending = savedInstanceState == null && prefs.resumeLast
        if (savedInstanceState == null) syncTraktInBackground()
        scheduleAdapter = ProgrammeAdapter(::onProgrammeClick, ::scheduleOptions)
        binding.liveSchedule.layoutManager = LinearLayoutManager(this)
        binding.liveSchedule.adapter = scheduleAdapter
        channelAdapter = ChannelAdapter(epg, lifecycleScope, ::onChannelClick, ::channelOptions, ::onChannelFocused)
        mediaAdapter = MediaAdapter(::openMedia, ::mediaOptions) { lastItemPos = it }
        binding.categories.layoutManager = LinearLayoutManager(this)
        binding.categories.adapter = categoryAdapter
        binding.items.layoutManager = LinearLayoutManager(this)
        binding.items.adapter = channelAdapter
        binding.settings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        pills.forEachIndexed { index, pill ->
            pill.scaleOnFocus(1.06f)
            pill.setOnClickListener {
                when (index) {
                    1 -> openGuide()
                    4 -> startActivity(SearchActivity.intent(this))
                    else -> {
                        // Live TV tab while already in Live TV: show or hide the group list.
                        if (index == 0 && mode == "live") { if (groupsShown) showChannels() else showGroups() }
                        else { currentTab = index; markTab(); selectMode(if (index == 0) "live" else if (index == 2) "movies" else "series") }
                    }
                }
            }
        }
        binding.settings.scaleOnFocus(1.06f)
        binding.nav.visibility = View.GONE
        binding.settings.visibility = View.GONE
        markTab()
        WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData(SyncWorker.MANUAL).observe(this) { infos ->
            val info = infos?.firstOrNull() ?: return@observe
            when (info.state) {
                WorkInfo.State.RUNNING -> {
                    setSyncing(true, info.progress.getString(SyncWorker.KEY_STAGE) ?: "Starting…")
                    // The channels are saved long before the guide finishes: show them now, so TV can be watched meanwhile.
                    if (info.progress.getBoolean(SyncWorker.KEY_READY, false) && !shownThisSync) { shownThisSync = true; loadData() }
                }
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> setSyncing(true, "Waiting to start…")
                else -> { setSyncing(false); shownThisSync = false; loadData() }
            }
        }
    }

    /** One place decides what the Refresh button and the top of the screen say about a running update. */
    private fun setSyncing(on: Boolean, stage: String = "") {
        syncRunning = on
        binding.syncProgress.visibility = if (on) View.VISIBLE else View.GONE
        if (on) { binding.status.visibility = View.VISIBLE; binding.status.text = stage }
    }

    override fun onStart() {
        super.onStart()
        if (mode == "live") mini.resume()
    }

    override fun onDestroy() {
        super.onDestroy()
        // A stream still held by this screen when it is destroyed (and not handed to full screen) is closed here.
        if (isFinishing) mini.destroy()
    }

    override fun onStop() {
        super.onStop()
        previewJob?.cancel()
        app.xtrmeplayer.data.HomeRows.refreshAsync(this)
        mini.release() // every open stream counts against the provider's connection limit
    }

    override fun onResume() {
        super.onResume()
        if (mode == "live") mini.adoptReturned() // the stream the full-screen player gave back
        markTab()
        // Coming back from full screen (or another screen) the lists are reloaded, and the cursor would fall to the
        // first row. Put it back on the row it was on.
        if (lastItemPos >= 0 && !groupsShown) focusItemsWhenLoaded = true
        loadData()
    }

    /** A slow list load is recorded in Settings > Problem report, so a lagging screen can be reported with numbers. */
    private fun noteIfSlow(started: Long) {
        val took = SystemClock.elapsedRealtime() - started
        if (took > 1500) CrashLog.note(this, "Slow list load: $took ms (mode $mode, group $categoryId, update running: $syncRunning)")
    }

    private fun updateEmptyState(empty: Boolean) {
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        if (categoryId == "continue") { binding.emptyState.text = "Nothing in progress. Start a movie or episode and it will appear here."; return }
        binding.emptyState.text = if (syncRunning) "Loading your channels. The first download takes a few minutes and nothing can be browsed until the channel list is saved. After that you can watch while the TV guide finishes."
        else "Nothing here yet. Press Refresh to download your channels."
    }

    /** On a fresh start, refresh the Trakt watched list if it is linked and more than 12 hours old. */
    private fun syncTraktInBackground() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val store = app.xtrmeplayer.data.TraktStore(this@MainActivity)
                if (!store.load().linked) return@launch
                val cache = app.xtrmeplayer.data.TraktCache(this@MainActivity)
                val now = System.currentTimeMillis() / 1000
                if (now - cache.load().fetched < 12 * 3600) return@launch
                app.xtrmeplayer.data.TraktClient(store).syncWatched(cache, now)
            } catch (_: Exception) { }
        }
    }

    /** The catalogue kind the current tab shows. */
    private fun kind() = if (mode == "movies") "vod" else mode

    private fun markTab() = pills.forEachIndexed { index, pill -> pill.isSelected = index == currentTab }

    // The guide opens in the live group being browsed, not the whole lineup.
    private fun openGuide() = startActivity(GuideActivity.intent(this, if (mode == "live" && categoryId != "recent") categoryId else "*", if (mode == "live") prefs.lastChannelId.ifBlank { null } else null))

    private fun selectMode(value: String) {
        mode = value; categoryId = "*"; lastItemPos = -1
        loadData()
    }

    /** With no group column in Live TV, the tab says which group is showing. */
    /** The provider's name, shown in the top bar only when there is more than one. */
    private val providerLabel: String? by lazy {
        val all = app.xtrmeplayer.data.CredentialStore(this).all()
        if (all.size > 1) all.firstOrNull { it.id == app.xtrmeplayer.data.ProviderState.activeId(this) }?.name else null
    }

    private fun updateTabLabel() {
        val name = categories.firstOrNull { it.id == categoryId }?.name?.take(24)
        binding.tabLive.text = if (mode == "live" && !name.isNullOrBlank()) "${getString(R.string.live_tv)}  \u00B7  $name" else getString(R.string.live_tv)
        // The top bar says where you are: the section and, in Live TV, the group.
        val section = when (mode) { "movies" -> getString(R.string.movies); "series" -> getString(R.string.series); else -> getString(R.string.live_tv) }
        val where = if (mode == "live" && !name.isNullOrBlank()) "$section  \u00B7  $name" else section
        binding.sectionLabel.text = providerLabel?.let { "$where  \u00B7  $it" } ?: where
    }

    private fun selectCategory(value: String) {
        categoryId = value; lastItemPos = -1
        updateTabLabel()
        // Don't leave the previous group's list on screen while the new one loads: it looked like "all channels again".
        // submitList(null) clears at once. An empty list would be diffed against the old one in the background,
        // and diffing thousands of rows into a different group takes seconds on a TV, so the old list stayed up.
        channelAdapter.submitList(null)
        mediaAdapter.submitList(null)
        loadItems()
    }

    private fun loadData() {
        lifecycleScope.launch {
            val (loadedCategories, lastSync) = withContext(Dispatchers.IO) {
                db.categories(if (mode == "movies") "vod" else mode, prefs.hideAdult) to db.lastSync()
            }
            val hasContinue = mode != "live" && withContext(Dispatchers.IO) { db.continueIds(mode, hideAdult = prefs.hideAdult).isNotEmpty() }
            categories = buildList {
                if (mode == "live") {
                    add(Category("*", getString(R.string.all_channels), -2))
                    add(Category("fav", getString(R.string.favourites), -1))
                    if (prefs.recentChannels.isNotEmpty()) add(Category("recent", "Recent channels", -4))
                } else {
                    add(Category("*", "All", -1))
                    if (hasContinue) add(Category("continue", "Continue watching", -3))
                }
                val hidden = prefs.hiddenGroups
                addAll(loadedCategories.filterNot { prefs.groupKey(kind(), it.id) in hidden })
            }
            // A fresh start opens in the group the last channel was played from, not in All channels.
            if (startupPending && mode == "live" && prefs.lastGroupId.isNotBlank() && categories.any { it.id == prefs.lastGroupId && !it.adult }) categoryId = prefs.lastGroupId
            if (categories.none { it.id == categoryId }) categoryId = "*"
            categoryAdapter.selected = categoryId
            categoryAdapter.submitList(categories)
            updateTabLabel()
            val (guide, syncError, warnings) = withContext(Dispatchers.IO) { Triple(db.meta("epg_status"), db.meta("sync_error"), db.meta("sync_warnings")) }
            if (!syncRunning) {
                val problem = syncError.isNotBlank()
                val empty = lastSync == 0L
                // The routine "Updated … Guide: …" line lives in Settings now; the home screen only speaks up when something is wrong.
                binding.status.visibility = if (problem || empty) View.VISIBLE else View.GONE
                binding.status.text = when {
                    problem -> "Last update failed: $syncError  ·  Press Refresh to try again"
                    empty -> getString(R.string.no_items)
                    else -> ""
                }
            }
            loadItems()
        }
    }

    private fun loadItems() {
        itemsJob?.cancel() // a newer choice wins; an older, slower query must not overwrite it
        // Only an empty list says "Loading…". A reload of a list that is already on screen must not cover it or move it.
        if ((binding.items.adapter?.itemCount ?: 0) == 0) {
            binding.emptyState.text = "Loading…"
            binding.emptyState.visibility = View.VISIBLE
        }
        val started = SystemClock.elapsedRealtime()
        itemsJob = lifecycleScope.launch {
            if (mode == "live") {
                val channels = withContext(Dispatchers.IO) {
                    visible(if (categoryId == "recent") prefs.recentChannels.mapNotNull { db.channel(it) }.filterNot { it.adult && prefs.hideAdult }
                        else db.channels(categoryId, categoryId == "fav", prefs.hideAdult))
                }
                visibleChannels = channels
                setLivePanel(true)
                // Set the layout manager and adapter only when the list changes kind. Setting them again on every reload
                // (an update finishing, coming back to the screen) rebuilt the list: scrolling reset and the cursor was lost.
                showViewButton(false)
                if (binding.items.adapter !== channelAdapter) {
                    binding.items.layoutManager = LinearLayoutManager(this@MainActivity)
                    binding.items.adapter = channelAdapter
                }
                channelAdapter.submitList(channels) {
                    if (focusItemsWhenLoaded) { focusItemsWhenLoaded = false; restoreItemFocus() }
                }
                updateEmptyState(channels.isEmpty())
                noteIfSlow(started)
                // First list of a fresh start: tune the last non-adult channel watched.
                if (startupPending && channels.isNotEmpty()) {
                    startupPending = false
                    // On its row when it is in this group; otherwise it still plays, just without a row to land on.
                    val last = channels.firstOrNull { it.id == prefs.lastChannelId }
                        ?: withContext(Dispatchers.IO) { db.channel(prefs.lastChannelId) }
                    last?.takeIf { !it.adult }?.let(::tuneTo)
                }
            } else {
                setLivePanel(false)
                val (media, watched) = withContext(Dispatchers.IO) {
                    val list = if (categoryId == "continue") db.continueIds(mode, hideAdult = prefs.hideAdult).mapNotNull { db.mediaItem(mode, it) }
                    else db.media(mode, categoryId, prefs.hideAdult)
                    list to (if (mode == "movies") app.xtrmeplayer.data.overlayMovies(list, db.watchMap("movie"), app.xtrmeplayer.data.TraktCache(this@MainActivity).load())
                             else emptyMap<String, app.xtrmeplayer.data.WatchState>())
                }
                showViewButton(true)
                val layout = prefs.mediaLayout(mode)
                val list = layout == "list"
                val columns = when (layout) { "big" -> 4; "bigger" -> 3; else -> 6 }
                val scale = when (layout) { "big" -> 1.45f; "bigger" -> 1.8f; else -> 1.0f }
                if (binding.items.adapter !== mediaAdapter || mediaAdapter.listMode != list || mediaAdapter.posterScale != scale) {
                    mediaAdapter.listMode = list
                    mediaAdapter.posterScale = scale
                    binding.items.layoutManager = if (list) LinearLayoutManager(this@MainActivity) else GridLayoutManager(this@MainActivity, columns)
                    binding.items.adapter = mediaAdapter
                }
                mediaAdapter.submitList(sortMedia(media, watched)) {
                    if (focusItemsWhenLoaded) { focusItemsWhenLoaded = false; restoreItemFocus() }
                }
                mediaAdapter.setWatch(watched)
                updateEmptyState(media.isEmpty())
            }
        }
    }

    private val layoutNames = listOf("posters" to "small posters", "big" to "big posters", "bigger" to "bigger posters", "list" to "list with rating and plot")

    private val sortNames = listOf("provider" to "Provider order", "az" to "A to Z", "za" to "Z to A", "rating" to "Highest rated",
        "unwatched" to "Unwatched first", "recent" to "Recently watched")

    private fun sortOptions() = if (mode == "movies") sortNames else sortNames.filter { it.first !in setOf("unwatched", "recent") }

    private fun sortMedia(list: List<MediaItem>, watched: Map<String, app.xtrmeplayer.data.WatchState>): List<MediaItem> {
        if (categoryId == "continue") return list // newest first, as it was watched
        return when (prefs.mediaSort(mode)) {
            "az" -> list.sortedBy { it.name.lowercase() }
            "za" -> list.sortedByDescending { it.name.lowercase() }
            "rating" -> list.sortedByDescending { it.rating.toDoubleOrNull() ?: -1.0 }
            "unwatched" -> list.sortedBy { watched[it.id]?.watched == true }
            "recent" -> list.sortedByDescending { watched[it.id]?.updated ?: 0L }
            else -> list
        }
    }

    /** The View button above the movie and series list: how it is laid out and sorted, both remembered. */
    private fun showViewButton(show: Boolean) {
        val button = binding.viewButton
        button.visibility = if (show) View.VISIBLE else View.GONE
        (binding.items.layoutParams as android.widget.FrameLayout.LayoutParams).let {
            it.topMargin = if (show) (44 * resources.displayMetrics.density).toInt() else 0
            binding.items.layoutParams = it
        }
        if (!show) return
        val sort = sortOptions().firstOrNull { it.first == prefs.mediaSort(mode) } ?: sortNames[0]
        val layoutName = layoutNames.firstOrNull { it.first == prefs.mediaLayout(mode) }?.second ?: layoutNames[0].second
        button.text = "View: $layoutName  \u00B7  ${sort.second}"
        button.scaleOnFocus(1.05f)
        button.setOnClickListener {
            val layout = prefs.mediaLayout(mode)
            val current = prefs.mediaSort(mode)
            val options = mutableListOf<Option>()
            layoutNames.forEach { (key, name) ->
                options += Option((if (key == layout) "\u2713 " else "") + "Show as $name") { prefs.setMediaLayout(mode, key); loadData() }
            }
            sortOptions().forEach { (key, name) ->
                options += Option((if (key == current) "\u2713 " else "") + "Sort: $name") { prefs.setMediaSort(mode, key); loadData() }
            }
            val what = if (mode == "movies") "movies" else "series"
            options += Option("Erase all watch history of $what\u2026") {
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Erase all watch history of $what?")
                    .setMessage("Progress, watched marks and Continue watching for every title are removed from this device, and from the Google TV home screen. Trakt is not changed.")
                    .setPositiveButton("Erase") { _, _ ->
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) { app.xtrmeplayer.data.WatchNext.forget(this@MainActivity, db.clearAllWatch(mode)) }
                            Toast.makeText(this@MainActivity, "Watch history erased", Toast.LENGTH_SHORT).show()
                            if (categoryId == "continue") categoryId = "*"
                            loadData()
                        }
                    }
                    .setNegativeButton("Cancel", null).show()
            }
            showOptions(this, "View", options)
        }
    }

    /** OK on a channel plays it in the mini player; OK on the one that is already playing goes full screen. */
    private fun onChannelClick(channel: Channel) {
        previewJob?.cancel()
        if (mini.active && mini.channel?.id == channel.id) {
            mini.handOff() // the stream keeps playing; the full-screen player takes it over
            startGrowing(if (categoryId == "recent") PlayerActivity.channelIntent(this, channel.id, prefs.recentChannels) else PlayerActivity.channelIntent(this, channel.id, categoryId, categoryId == "fav"), binding.miniFrame)
        } else {
            playMini(channel)
            showSchedule(channel)
        }
    }

    /** Position the user last rested on in the list, so focus can go back there if the TV drops it. */
    private var lastItemPos = -1

    /**
     * When a list row is rebuilt under the cursor, Android hands focus to the first focusable view, the Search button.
     * That is not a move the user made (focus came from nowhere), so put the cursor back on the row it was on.
     */
    private fun guardFocus() {
        binding.root.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            if (old == null && new != null && lastItemPos >= 0 && new.id == R.id.settings) {
                binding.items.post {
                    val pos = lastItemPos.coerceAtMost((binding.items.adapter?.itemCount ?: 1) - 1)
                    binding.items.scrollToPosition(pos)
                    binding.items.post { binding.items.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
                }
            }
        }
    }

    private fun onChannelFocused(channel: Channel) {
        lastItemPos = visibleChannels.indexOfFirst { it === channel }.takeIf { it >= 0 } ?: visibleChannels.indexOfFirst { it.id == channel.id }
        showSchedule(channel)
        previewJob?.cancel()
        if (prefs.previewOnFocus && mini.channel?.id != channel.id) {
            previewJob = lifecycleScope.launch { delay(prefs.previewDelaySeconds * 1000L); playMini(channel) }
        }
    }

    /** The programme list of the highlighted channel, in place of the details box. Select on a past programme replays it. */
    private fun showScheduleList() {
        if (scheduleAdapter.itemCount == 0) { Toast.makeText(this, "No programme list for this channel", Toast.LENGTH_SHORT).show(); return }
        scheduleOrigin = lastItemPos
        scheduleOpen = true
        closeScheduleOnBack.isEnabled = true
        binding.liveDetail.visibility = View.GONE
        binding.liveSchedule.visibility = View.VISIBLE
        binding.liveSchedule.scrollToPosition(liveRow)
        var tries = 0
        fun attempt() {
            val row = binding.liveSchedule.findViewHolderForAdapterPosition(liveRow)?.itemView
            if (row != null && row.requestFocus()) return
            if (++tries < 20) binding.liveSchedule.postDelayed(::attempt, 50)
        }
        binding.liveSchedule.post(::attempt)
    }

    private fun hideScheduleList() {
        // Hiding the list makes Android hand focus to the nearest channel row, which would overwrite the remembered
        // position with a row level with the programme that was selected. Put the remembered one back.
        val origin = scheduleOrigin.takeIf { it >= 0 } ?: lastItemPos
        scheduleOpen = false
        closeScheduleOnBack.isEnabled = false
        binding.liveSchedule.visibility = View.GONE
        binding.liveDetail.visibility = View.VISIBLE
        lastItemPos = origin
        restoreItemFocus(origin)
    }

    /** Bottom right of Live TV: the programme on now (or the next one) for the highlighted channel, and what follows it. */
    private fun showDetail(programmes: List<Programme>, now: Long) {
        val current = programmes.firstOrNull { it.start <= now && it.stop > now } ?: programmes.firstOrNull { it.start > now }
        if (current == null) {
            binding.detailTitle.text = "No guide information"
            binding.detailTime.text = ""
            binding.detailProgress.visibility = View.GONE
            binding.detailDescription.text = ""
            binding.detailNext.text = ""
            return
        }
        val live = current.start <= now
        binding.detailTitle.text = current.title
        binding.detailTime.text = (if (live) "NOW  \u00B7  " else "") + "${time(current.start)} \u2013 ${time(current.stop)}"
        binding.detailProgress.visibility = if (live) View.VISIBLE else View.GONE
        binding.detailProgress.progress = progressPercent(current, now)
        binding.detailDescription.text = current.description.ifBlank { "No description available." }
        // Always three: what is on, then the next two.
        val following = programmes.filter { it.start >= current.stop }.sortedBy { it.start }.take(2)
        binding.detailNext.text = following.mapIndexed { i, p -> "${if (i == 0) "Next" else "Later"}  \u00B7  ${time(p.start)}  ${p.title}" }.joinToString("\n")
    }

    /** The programme list with replays, as a menu: the Live TV screen shows details, not a list. */
    private fun showProgrammeList(channel: Channel) {
        shownChannel = channel
        lifecycleScope.launch {
            val now = System.currentTimeMillis()
            val from = Catchup.windowStart(channel, now) ?: (now - 60 * 60_000L)
            val programmes = epg.schedule(channel, from, now + 12 * 60 * 60_000L)
            if (programmes.isEmpty()) { Toast.makeText(this@MainActivity, "No guide information for this channel", Toast.LENGTH_SHORT).show(); return@launch }
            showOptions(this@MainActivity, channel.name, programmes.map { p ->
                Option("${time(p.start)}  ${p.title}" + (if (p.stop <= now) "   (replay)" else if (p.start <= now) "   (now)" else "")) { onProgrammeClick(p) }
            })
        }
    }

    private fun showSchedule(channel: Channel) {
        shownChannel = channel
        binding.liveTitle.text = channel.name
        scheduleJob?.cancel()
        scheduleJob = lifecycleScope.launch {
            delay(150) // skip the work while the user is still scrolling through channels
            val now = System.currentTimeMillis()
            // Channels with an archive also list what already aired, so it can be replayed.
            val archiveFrom = Catchup.windowStart(channel, now)
            scheduleAdapter.replayFrom = archiveFrom ?: Long.MAX_VALUE
            val programmes = epg.schedule(channel, archiveFrom ?: (now - 60 * 60_000L), now + 12 * 60 * 60_000L)
            scheduleAdapter.submitList(programmes) {
                // Open on the programme that is on now, not at the oldest replay.
                val live = programmes.indexOfFirst { it.start <= now && it.stop > now }
                liveRow = live.coerceAtLeast(0)
                if (live > 0) binding.liveSchedule.scrollToPosition(live)
            }
            binding.liveSub.text = if (programmes.isEmpty()) "No guide information for this channel" else "Select to watch"
            showDetail(programmes, now)
        }
    }

    /** OK on a programme: the channel plays when it is on or coming up; one that already aired is replayed from the archive. */
    private fun onProgrammeClick(programme: Programme) {
        val channel = shownChannel ?: return
        val now = System.currentTimeMillis()
        when {
            programme.stop > now -> onChannelClick(channel)
            Catchup.canReplay(channel, programme, now) -> playCatchup(channel, programme) { mini.release() }
            else -> Toast.makeText(this, "This programme is no longer in the archive", Toast.LENGTH_SHORT).show()
        }
    }

    private fun scheduleOptions(programme: Programme) {
        val channel = shownChannel
        val now = System.currentTimeMillis()
        val replay = if (channel != null && Catchup.canReplay(channel, programme, now))
            listOf(Option(if (programme.stop > now) "Watch from the start" else "Watch (catch-up)") { playCatchup(channel, programme) { mini.release() } })
        else emptyList()
        programmeOptions(this, programme.title, replay)
    }

    private fun setLivePanel(live: Boolean) {
        binding.livePanel.visibility = if (live) View.VISIBLE else View.GONE
        applyListLayout()
        val end = if (live) 12 else 40
        binding.items.setPadding(binding.items.paddingLeft, binding.items.paddingTop, (end * resources.displayMetrics.density).toInt(), binding.items.paddingBottom)
        if (!live) { previewJob?.cancel(); mini.forget() }
    }

    /** CH and Page +/- move the list a screen at a time, as in the guide. Changing channel is for the full-screen player. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            FastKeys.held = event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0
        }
        // Holding Up/Down in a list: move several rows per key repeat (more the longer it is held) instead of one at a time,
        // which is what made scrolling crawl on the TV.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount >= 2 && !groupsShown && !scheduleOpen &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
            val focus = currentFocus
            val row = binding.items.focusedChild
            val manager = (binding.items.layoutManager as? LinearLayoutManager)?.takeIf { it !is androidx.recyclerview.widget.GridLayoutManager }
            val count = binding.items.adapter?.itemCount ?: 0
            if (focus != null && row != null && manager != null && count > 1 && isInside(focus, binding.items)) {
                val at = binding.items.getChildAdapterPosition(row)
                val step = if (event.repeatCount < 8) 2 else 4
                val target = (at + if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) -step else step).coerceIn(0, count - 1)
                if (target != at) {
                    lastItemPos = target
                    binding.items.scrollToPosition(target)
                    binding.items.post { binding.items.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus() }
                }
                return true
            }
        }
        if (mode == "live" && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val digit = NumberEntry.digitOf(event.keyCode)
            if (digit >= 0) { numberEntry.digit(digit); return true }
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val focus = currentFocus
            // Further left than the group list is the tab menu; further right than the schedule are Search, Refresh and Settings.
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && focus != null && isInside(focus, binding.categories)) return true // nothing further left; Back goes to the main menu
            // Right from the channel list opens its programme list (what aired, what is on, what is next); Left closes it.
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && mode == "live" && !groupsShown && !scheduleOpen && focus != null && isInside(focus, binding.items)) { showScheduleList(); return true }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && scheduleOpen && focus != null && isInside(focus, binding.liveSchedule)) { hideScheduleList(); return true }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && mode == "live" && focus != null && isInside(focus, binding.livePanel)) return true // nothing further right
        }
        // In the programme list, Up on the first entry and Down on the last stay put. Otherwise Android moves the cursor to
        // whichever channel row is nearest, which is not the channel the list belongs to.
        if (scheduleOpen && event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
            val focus = currentFocus
            val row = binding.liveSchedule.focusedChild
            if (focus != null && row != null && isInside(focus, binding.liveSchedule)) {
                val at = binding.liveSchedule.getChildAdapterPosition(row)
                val last = (binding.liveSchedule.adapter?.itemCount ?: 1) - 1
                if ((event.keyCode == KeyEvent.KEYCODE_DPAD_UP && at <= 0) || (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && at >= last)) return true
            }
        }
        // Up from the first channel goes to the last, and Down from the last to the first, as in the full-screen player.
        if (mode == "live" && !groupsShown && !scheduleOpen && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
            val focus = currentFocus
            val row = binding.items.focusedChild
            val count = binding.items.adapter?.itemCount ?: 0
            if (focus != null && row != null && isInside(focus, binding.items) && count > 1) {
                val at = binding.items.getChildAdapterPosition(row)
                val target = when {
                    event.keyCode == KeyEvent.KEYCODE_DPAD_UP && at == 0 -> count - 1
                    event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && at == count - 1 -> 0
                    else -> -1
                }
                if (target >= 0) { lastItemPos = target; restoreItemFocus(target); return true }
            }
        }
        if (mode == "live" && event.action == KeyEvent.ACTION_DOWN) {
            val focus = currentFocus
            // Left from the channel list shows the groups; Right from the group list goes back to the channels.
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && !groupsShown && focus != null && isInside(focus, binding.items)) { showGroups(); return true }
            // Right on a group is the same as OK on it: open that group (not the one that was open before).
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && groupsShown && focus != null && isInside(focus, binding.categories)) { focus.performClick(); return true }
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val action = KeyMapStore.get(this).resolve(KeyContext.BROWSE, event.keyCode)
            if (action != null && runKeyAction(action, event.repeatCount)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** Starts a channel in the mini player and remembers the group it was chosen from, for the next start. */
    private fun playMini(channel: Channel) {
        if (!channel.adult && categories.none { it.id == categoryId && it.adult }) prefs.lastGroupId = categoryId
        mini.play(channel)
    }

    /** Play a channel in the mini player and put the cursor on its row. */
    private fun tuneTo(channel: Channel) {
        val index = visibleChannels.indexOfFirst { it.id == channel.id }
        playMini(channel)
        showSchedule(channel)
        if (index >= 0) {
            lastItemPos = index
            binding.items.scrollToPosition(index)
            binding.items.post { binding.items.findViewHolderForAdapterPosition(index)?.itemView?.requestFocus() }
        }
    }

    /** 0: back to the channel watched before this one. */
    private fun recallChannel() {
        val previous = visibleChannels.firstOrNull { it.id == prefs.previousChannelId }
        if (previous != null) tuneTo(previous) else Toast.makeText(this, "No previous channel", Toast.LENGTH_SHORT).show()
    }

    /** What a mapped key does on the home screen. Returns false when it does not apply here, so the key behaves as usual. */
    private fun runKeyAction(action: KeyAction, repeat: Int): Boolean {
        if (repeat > 0 && action != KeyAction.PAGE_UP && action != KeyAction.PAGE_DOWN) return false
        return when (action) {
            KeyAction.PAGE_UP, KeyAction.PAGE_DOWN -> {
                val list = focusedList() ?: return false
                page(list, if (action == KeyAction.PAGE_UP) -1 else 1); true
            }
            KeyAction.OPTIONS -> currentFocus?.performLongClick() ?: false
            KeyAction.FAVOURITE -> {
                val channel = if (mode == "live") visibleChannels.getOrNull(lastItemPos) ?: shownChannel else null
                channel?.let { toggleFavourite(it); true } ?: false
            }
            KeyAction.GROUP_LIST -> { showGroups(); true }
            KeyAction.NEXT_GROUP -> { changeGroup(1); true }
            KeyAction.PREVIOUS_GROUP -> { changeGroup(-1); true }
            KeyAction.RECALL -> if (mode == "live") { recallChannel(); true } else false
            KeyAction.SEARCH_TITLE -> {
                val name = if (mode == "live") shownChannel?.name?.let { ChannelName.base(it) } else null
                name?.let { startActivity(SearchActivity.intent(this, it)); true } ?: false
            }
            KeyAction.OPEN_SEARCH -> { startActivity(SearchActivity.intent(this)); true }
            KeyAction.OPEN_GUIDE -> { openGuide(); true }
            KeyAction.FOCUS_MENU -> { HubActivity.open(this); true }
            else -> false
        }
    }

    private fun isInside(view: View, ancestor: View): Boolean {
        var v: View? = view
        while (v != null) { if (v === ancestor) return true; v = v.parent as? View }
        return false
    }

    /** Live TV: swap the channel list for the group list (the picture and schedule stay, and get the room the column used to take). */
    private fun showGroups() {
        if (mode != "live") { focusGroups(); return }
        groupsShown = true
        applyListLayout()
        focusGroups()
    }

    private fun showChannels(focus: Boolean = true) {
        if (!groupsShown) return
        groupsShown = false
        applyListLayout()
        if (focus) restoreItemFocus()
    }

    private fun restoreItemFocus(at: Int = lastItemPos) {
        val last = ((binding.items.adapter?.itemCount ?: 1) - 1).coerceAtLeast(0)
        val position = at.coerceIn(0, last)
        binding.items.scrollToPosition(position)
        // The list was only just filled, so the row may not be laid out yet. Keep trying until it exists; otherwise the
        // request does nothing and Android picks a row by position (often the one level with the group that was pressed).
        var tries = 0
        fun attempt() {
            val row = binding.items.findViewHolderForAdapterPosition(position)?.itemView
            if (row != null && row.requestFocus()) return
            if (++tries < 20) binding.items.postDelayed(::attempt, 50)
        }
        binding.items.post(::attempt)
    }

    /** Live TV has no permanent group column and gives the picture more room. Movies and Series keep the group column beside the list. */
    private fun applyListLayout() {
        val live = mode == "live"
        val groups = binding.categories.layoutParams as android.widget.LinearLayout.LayoutParams
        val items = binding.itemsFrame.layoutParams as android.widget.LinearLayout.LayoutParams
        val panel = binding.livePanel.layoutParams as android.widget.LinearLayout.LayoutParams
        if (live) {
            groups.width = 0; groups.weight = 1f
            items.weight = 1f
            panel.weight = 1.2f
            binding.categories.visibility = if (groupsShown) View.VISIBLE else View.GONE
            binding.itemsFrame.visibility = if (groupsShown) View.GONE else View.VISIBLE
        } else {
            groupsShown = false
            groups.width = (280 * resources.displayMetrics.density).toInt(); groups.weight = 0f
            binding.categories.visibility = View.VISIBLE
            binding.itemsFrame.visibility = View.VISIBLE
        }
        binding.categories.layoutParams = groups
        binding.itemsFrame.layoutParams = items
        binding.livePanel.layoutParams = panel
        closeGroupsOnBack.isEnabled = false // Back from the group list leaves Live TV for the main menu
    }

    private fun focusGroups() {
        val index = categories.indexOfFirst { it.id == categoryId }.coerceAtLeast(0)
        binding.categories.scrollToPosition(index)
        // The group list was hidden a moment ago, so its rows may not be laid out yet. Keep trying until the row exists,
        // otherwise focus stays behind and the next Down press moves through the (hidden) channel list instead.
        var tries = 0
        fun attempt() {
            val row = binding.categories.findViewHolderForAdapterPosition(index)?.itemView
            if (row != null && row.requestFocus()) return
            if (++tries < 20) binding.categories.postDelayed(::attempt, 50) else binding.categories.requestFocus()
        }
        binding.categories.post(::attempt)
    }

    private fun changeGroup(step: Int) {
        if (categories.isEmpty()) return
        val current = categories.indexOfFirst { it.id == categoryId }.coerceAtLeast(0)
        val target = categories[(current + step + categories.size) % categories.size]
        categoryAdapter.selected = target.id
        categoryAdapter.notifyDataSetChanged()
        selectCategory(target.id)
    }

    private fun focusedList(): androidx.recyclerview.widget.RecyclerView? {
        var view: View? = currentFocus
        while (view != null) {
            if (view is androidx.recyclerview.widget.RecyclerView) return view
            view = view.parent as? View
        }
        return null
    }

    private fun page(list: androidx.recyclerview.widget.RecyclerView, direction: Int) {
        val target = pageList(list, direction) ?: return
        if (list === binding.items) lastItemPos = target
    }

    // ------------------------------------------------------------------ context menus (hold OK or Menu)

    /** Drops hidden channels, and channels whose group is hidden, from what is shown. */
    private fun visible(list: List<Channel>): List<Channel> {
        val channels = prefs.hiddenChannels
        val groups = prefs.hiddenGroups
        if (channels.isEmpty() && groups.isEmpty()) return list
        return list.filterNot { it.id in channels || prefs.groupKey("live", it.categoryId) in groups }
    }

    private fun channelOptions(channel: Channel) = showOptions(this, channel.name, listOf(
        Option(if (mini.active && mini.channel?.id == channel.id) "Watch full screen" else "Watch") { onChannelClick(channel) },
        Option(if (channel.favourite) "Remove from favourites" else "Add to favourites") { toggleFavourite(channel) },
        Option("Other versions of this channel") { startActivity(SearchActivity.intent(this, ChannelName.base(channel.name))) },
        // The catch-up line opens what can be replayed; channels without an archive still get their programme list.
        Option(if (channel.archive) Catchup.describe(channel) else "Programmes") { showProgrammeList(channel) },
        Option("Show in guide") { startActivity(GuideActivity.intent(this, categoryId, channel.id)) },
        Option("Hide channel") {
            prefs.hiddenChannels = prefs.hiddenChannels + channel.id
            Toast.makeText(this, "Hidden. Settings > Manage groups brings it back.", Toast.LENGTH_LONG).show()
            loadItems()
        },
    ))

    private fun groupOptions(group: Category) {
        val options = mutableListOf(Option("Open") { selectCategory(group.id) })
        if (mode == "live") options += Option("Open in guide") { startActivity(GuideActivity.intent(this, group.id)) }
        if (group.id != "*" && group.id != "fav" && group.id != "recent") options += Option("Hide group") {
            prefs.storedHiddenGroups = prefs.storedHiddenGroups + prefs.groupKey(kind(), group.id)
            Toast.makeText(this, "Hidden. Settings > Manage groups brings it back.", Toast.LENGTH_LONG).show()
            if (categoryId == group.id) categoryId = "*"
            loadData()
        }
        options += Option("Manage groups (hide several at once)") { startActivity(Intent(this, ManageGroupsActivity::class.java)) }
        showOptions(this, group.name, options)
    }

    private fun mediaOptions(item: MediaItem) {
        val options = mutableListOf(Option(if (mode == "series") "Open" else "Play") { openMedia(item) })
        if (mode == "movies") {
            val key = "movie:${item.id}"
            val state = mediaAdapter.watch[item.id]
            if (WatchProgress.inProgress(state)) options += Option("Start over") {
                lifecycleScope.launch { withContext(Dispatchers.IO) { db.setWatched(key, item.name, false) }; openMedia(item) }
            }
            val watched = state?.watched == true
            options += Option(if (watched) "Mark as unwatched" else "Mark as watched") {
                lifecycleScope.launch {
                    val map = withContext(Dispatchers.IO) { db.setWatched(key, item.name, !watched); db.watchMap("movie") }
                    mediaAdapter.setWatch(map)
                }
            }
        }
        // Take it out of Continue watching, the watched marks and the Google TV home screen.
        val state = mediaAdapter.watch[item.id]
        if (mode == "series" || state != null) options += Option(if (mode == "series") "Clear watch history of this series" else "Remove from watch history") {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    val keys = if (mode == "series") db.clearSeriesWatch(item.id) else listOf("movie:${item.id}").also { db.setWatched(it[0], item.name, false) }
                    app.xtrmeplayer.data.WatchNext.forget(this@MainActivity, keys)
                }
                Toast.makeText(this@MainActivity, "Removed from the watch history", Toast.LENGTH_SHORT).show()
                loadData()
            }
        }
        options += Option("Other versions") { startActivity(SearchActivity.intent(this, ChannelName.base(item.name))) }
        showOptions(this, item.name, options)
    }

    private fun toggleFavourite(channel: Channel) {
        lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) { db.toggleFavourite(channel.id) }
            Toast.makeText(this@MainActivity, if (added) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
            loadItems()
        }
    }

    private fun openMedia(item: MediaItem) {
        startActivity(DetailsActivity.intent(this, if (mode == "series") "series" else "movies", item.id, item.name))
    }

    companion object {
        const val EXTRA_SECTION = "section"
        fun intent(context: android.content.Context, section: String) = Intent(context, MainActivity::class.java).putExtra(EXTRA_SECTION, section)
    }
}
