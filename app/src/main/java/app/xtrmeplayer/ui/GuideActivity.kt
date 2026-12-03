package app.xtrmeplayer.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.recyclerview.widget.LinearLayoutManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.Category
import app.xtrmeplayer.data.Catchup
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.KeyAction
import app.xtrmeplayer.data.KeyContext
import app.xtrmeplayer.data.KeyMapStore
import app.xtrmeplayer.data.ChannelName
import app.xtrmeplayer.data.EpgRepository
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.data.Programme
import app.xtrmeplayer.databinding.ActivityGuideBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The TV grid for one group, with the programme details and a mini player along the bottom. */
class GuideActivity : ThemedActivity(), GuideGridView.Listener {
    private lateinit var binding: ActivityGuideBinding
    private lateinit var mini: MiniPlayer
    private val db by lazy { PlayerDb.get(this) }
    private val epg by lazy { EpgRepository.get(this) }
    private val prefs by lazy { AppPrefs(this) }
    private val hideAdult by lazy { prefs.hideAdult }
    private var groups = listOf<Category>()
    private var groupIndex = 0
    private lateinit var groupAdapter: CategoryAdapter
    private val closeOnBack = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() = closeGroups() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGuideBinding.inflate(layoutInflater)
        setContentView(binding.root)
        mini = MiniPlayer(this, binding.guideMini, binding.guideMiniHint)
        // With more than one provider, say which one this guide is for.
        app.xtrmeplayer.data.CredentialStore(this).all().let { all ->
            if (all.size > 1) all.firstOrNull { it.id == app.xtrmeplayer.data.ProviderState.activeId(this) }?.let {
                binding.guideHeading.text = "${getString(app.xtrmeplayer.R.string.guide)}  \u00B7  ${it.name}"
            }
        }
        // Back from full screen on another channel (channel up/down there): put the cursor on the channel that is playing.
        mini.onAdopted = { channel -> binding.grid.selectChannel(channel.id) }
        binding.close.setOnClickListener { finish() }
        binding.groupButton.scaleOnFocus(1.05f)
        binding.close.scaleOnFocus(1.05f)
        binding.groupButton.setOnClickListener { openGroups() }
        groupAdapter = CategoryAdapter(onClick = { pickGroup(it) })
        binding.groupList.layoutManager = LinearLayoutManager(this)
        binding.groupList.adapter = groupAdapter
        onBackPressedDispatcher.addCallback(this, closeOnBack)
        binding.grid.replayable = { channel, programme -> Catchup.canReplay(channel, programme, System.currentTimeMillis()) }
        // Channels with an archive also load what already aired, so Left walks back through it.
        binding.grid.bind(lifecycleScope, this) { channel, from, to ->
            epg.schedule(channel, minOf(from, Catchup.windowStart(channel, System.currentTimeMillis()) ?: from), to)
        }
        lifecycleScope.launch {
            groups = withContext(Dispatchers.IO) {
                buildList {
                    add(Category("*", getString(app.xtrmeplayer.R.string.all_channels), -2))
                    add(Category("fav", getString(app.xtrmeplayer.R.string.favourites), -1))
                    val hidden = prefs.hiddenGroups
                    addAll(db.categories("live", hideAdult).filterNot { prefs.groupKey("live", it.id) in hidden })
                }
            }
            val wanted = intent.getStringExtra(EXTRA_CATEGORY) ?: "*"
            binding.grid.pendingSelect = intent.getStringExtra(EXTRA_CHANNEL)
            groupIndex = groups.indexOfFirst { it.id == wanted }.coerceAtLeast(0)
            loadGroup()
        }
    }

    override fun onStart() {
        super.onStart()
        mini.resume()
    }

    override fun onResume() {
        super.onResume()
        mini.adoptReturned() // the stream the full-screen player gave back
    }

    override fun onDestroy() {
        super.onDestroy()
        // A stream still held by this screen when it is destroyed (and not handed to full screen) is closed here.
        if (isFinishing) mini.destroy()
    }

    override fun onStop() {
        super.onStop()
        previewJob?.cancel()
        mini.release() // free the connection whenever the guide is left
    }

    private fun currentGroup(): Category = groups.getOrElse(groupIndex) { Category("*", "", 0) }

    /** The group list slides in from the left: from the Group button, or "Change group" in the context menu. */
    private fun openGroups() {
        if (groups.isEmpty()) return
        groupAdapter.selected = currentGroup().id
        groupAdapter.submitList(groups)
        val panel = binding.groupPanel
        panel.visibility = View.VISIBLE
        panel.translationX = -(panel.width.takeIf { it > 0 } ?: 600).toFloat()
        panel.animate().translationX(0f).setDuration(150).start()
        closeOnBack.isEnabled = true
        binding.groupList.scrollToPosition(groupIndex)
        binding.groupList.postDelayed({ binding.groupList.findViewHolderForAdapterPosition(groupIndex)?.itemView?.requestFocus() }, 120)
    }

    private fun closeGroups() {
        closeOnBack.isEnabled = false
        val panel = binding.groupPanel
        panel.animate().translationX(-panel.width.toFloat()).setDuration(120).withEndAction { panel.visibility = View.GONE }.start()
        binding.grid.requestFocus()
    }

    private fun pickGroup(group: Category) {
        val index = groups.indexOfFirst { it.id == group.id }
        if (index >= 0 && index != groupIndex) { groupIndex = index; loadGroup() }
        closeGroups()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Right from the group list goes back to the guide.
        if (binding.groupPanel.visibility == View.VISIBLE && event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            closeGroups(); return true
        }
        // Page up and down in the group panel.
        if (binding.groupPanel.visibility == View.VISIBLE && event.action == KeyEvent.ACTION_DOWN) {
            val action = KeyMapStore.get(this).resolve(KeyContext.BROWSE, event.keyCode)
            if (action == KeyAction.PAGE_UP || action == KeyAction.PAGE_DOWN) {
                pageList(binding.groupList, if (action == KeyAction.PAGE_UP) -1 else 1)
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && binding.groupPanel.visibility != View.VISIBLE) {
            val action = KeyMapStore.get(this).resolve(KeyContext.BROWSE, event.keyCode)
            if (action != null && runKeyAction(action)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onOptions(channel: Channel, programme: Programme?) {
        val group = currentGroup()
        val channelItems = listOf(
            Option(if (mini.active && mini.channel?.id == channel.id) "Watch full screen" else "Watch") { onActivate(channel, null) },
            Option(if (channel.favourite) "Remove from favourites" else "Add to favourites") { toggleFavourite(channel) },
            Option("Other versions of this channel") { startActivity(SearchActivity.intent(this, ChannelName.base(channel.name))) },
            Option("Hide channel") {
                prefs.hiddenChannels = prefs.hiddenChannels + channel.id
                Toast.makeText(this, "Hidden. Settings > Manage groups brings it back.", Toast.LENGTH_LONG).show()
                loadGroup()
            },
            Option("Change group (now ${group.name})") { openGroups() },
        )
        if (programme == null) { showOptions(this, channel.name, channelItems); return }
        val now = System.currentTimeMillis()
        val replay = if (Catchup.canReplay(channel, programme, now))
            listOf(Option(if (programme.stop > now) "Watch from the start" else "Watch (catch-up)") { playCatchup(channel, programme) { mini.release() } })
        else emptyList()
        programmeOptions(this, programme.title, replay + channelItems)
    }

    /** Reload the group but keep the cursor on this channel. */
    private fun keepRow(channelId: String) { binding.grid.pendingSelect = channelId; loadGroup() }

    private fun loadGroup() {
        val group = currentGroup()
        binding.groupButton.text = "${group.name}  ▸"
        lifecycleScope.launch {
            val channels = withContext(Dispatchers.IO) {
                val hiddenChannels = prefs.hiddenChannels
                val hiddenGroups = prefs.hiddenGroups
                db.channels(group.id, group.id == "fav", hideAdult).filterNot { it.id in hiddenChannels || prefs.groupKey("live", it.categoryId) in hiddenGroups }
            }
            binding.summary.text = "${channels.size} channels"
            binding.grid.setChannels(channels)
            if (channels.isEmpty()) {
                binding.guideTitle.text = "No channels in this group"
                binding.guideTime.text = group.name
                binding.guidePlot.text = ""
            }
            // Remote users expect to land in the grid, not on a button.
            binding.grid.requestFocus()
        }
    }

    // ------------------------------------------------------------------ grid callbacks

    private var selectedChannel: Channel? = null
    private var selectedProgramme: Programme? = null

    /** What a mapped key does in the guide. Paging is handled by the grid itself. */
    private fun runKeyAction(action: KeyAction): Boolean = when (action) {
        KeyAction.OPTIONS -> { binding.grid.openOptions(); true }
        KeyAction.FAVOURITE -> selectedChannel?.let { toggleFavourite(it); true } ?: false
        KeyAction.GROUP_LIST -> { openGroups(); true }
        KeyAction.NEXT_GROUP, KeyAction.PREVIOUS_GROUP -> {
            if (groups.isNotEmpty()) {
                groupIndex = (groupIndex + (if (action == KeyAction.NEXT_GROUP) 1 else -1) + groups.size) % groups.size
                loadGroup()
            }
            true
        }
        KeyAction.RECALL -> {
            lifecycleScope.launch {
                val previous = withContext(Dispatchers.IO) { prefs.previousChannelId.takeIf { it.isNotBlank() }?.let { db.channel(it) } }
                if (previous != null) mini.play(previous) else Toast.makeText(this@GuideActivity, "No previous channel", Toast.LENGTH_SHORT).show()
            }
            true
        }
        KeyAction.SEARCH_TITLE -> {
            val programme = selectedProgramme
            val query = programme?.title ?: selectedChannel?.name?.let { ChannelName.base(it) }
            query?.let { startActivity(SearchActivity.intent(this, it, guide = programme != null)); true } ?: false
        }
        KeyAction.OPEN_SEARCH -> { startActivity(SearchActivity.intent(this)); true }
        else -> false
    }

    private fun toggleFavourite(channel: Channel) {
        lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) { db.toggleFavourite(channel.id) }
            Toast.makeText(this@GuideActivity, if (added) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
            keepRow(channel.id)
        }
    }

    private var previewJob: kotlinx.coroutines.Job? = null
    private var lastSelectedChannel = ""

    override fun onSelectionChanged(channel: Channel, programme: Programme?) {
        selectedChannel = channel
        selectedProgramme = programme
        // Same setting and wait as the Live TV list: rest on a channel and it starts playing in the mini player.
        if (channel.id != lastSelectedChannel) {
            lastSelectedChannel = channel.id
            previewJob?.cancel()
            if (prefs.previewOnFocus && mini.channel?.id != channel.id && (programme == null || programme.stop > System.currentTimeMillis())) {
                previewJob = lifecycleScope.launch { kotlinx.coroutines.delay(prefs.previewDelaySeconds * 1000L); if (!channel.adult && !currentGroup().adult) prefs.lastGroupId = currentGroup().id; mini.play(channel) }
            }
        }
        val number = if (channel.number > 0) "${channel.number}  " else ""
        binding.guideTitle.text = programme?.title ?: "No guide information"
        binding.guideTime.text = number + channel.name + (programme?.let { "  ·  ${time(it.start)}–${time(it.stop)}" } ?: "")
        binding.guidePlot.text = programme?.description.orEmpty()
        // Spoken/screen-reader description of the grid, which draws everything itself.
        binding.grid.contentDescription = "TV guide. ${channel.name}. ${binding.guideTitle.text}"
    }

    override fun onActivate(channel: Channel, programme: Programme?) {
        val now = System.currentTimeMillis()
        if (programme != null && programme.stop <= now) {
            if (Catchup.canReplay(channel, programme, now)) playCatchup(channel, programme) { mini.release() }
            else Toast.makeText(this, "This programme is no longer in the archive.", Toast.LENGTH_SHORT).show()
            return
        }
        if (programme != null && programme.start > now) {
            Toast.makeText(this, "Starts at ${time(programme.start)}. Select a programme that is on now to watch ${channel.name}.", Toast.LENGTH_LONG).show()
            return
        }
        // Like Live TV: OK plays the channel in the mini player; OK again on the playing channel is full screen.
        if (mini.active && mini.channel?.id == channel.id) {
            mini.handOff()
            startGrowing(PlayerActivity.channelIntent(this, channel.id, currentGroup().id, currentGroup().id == "fav"), binding.guideMiniFrame)
        } else {
            if (!channel.adult && !currentGroup().adult) prefs.lastGroupId = currentGroup().id
            mini.play(channel)
        }
    }

    companion object {
        private const val EXTRA_CATEGORY = "category"
        private const val EXTRA_CHANNEL = "channel"
        fun intent(context: Context, categoryId: String, channelId: String? = null) =
            Intent(context, GuideActivity::class.java).putExtra(EXTRA_CATEGORY, categoryId).putExtra(EXTRA_CHANNEL, channelId)
    }
}
