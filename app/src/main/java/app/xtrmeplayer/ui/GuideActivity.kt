package app.xtrmeplayer.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.Category
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.EpgRepository
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.databinding.ActivityGuideBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One group's channels on the left; the focused channel's upcoming programmes on the right. */
class GuideActivity : AppCompatActivity() {
    private lateinit var binding: ActivityGuideBinding
    private val db by lazy { PlayerDb.get(this) }
    private val epg by lazy { EpgRepository.get(this) }
    private val hideAdult by lazy { AppPrefs(this).hideAdult }
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var scheduleAdapter: ProgrammeAdapter
    private var scheduleJob: Job? = null
    private var shown: Channel? = null
    private var groups = listOf<Category>()
    private var groupIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGuideBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.close.setOnClickListener { finish() }
        binding.groupButton.scaleOnFocus(1.05f)
        binding.close.scaleOnFocus(1.05f)
        binding.groupButton.setOnClickListener { cycleGroup(1) }
        binding.groupButton.setOnLongClickListener { cycleGroup(-1); true }
        scheduleAdapter = ProgrammeAdapter { _ -> shown?.let { startActivity(PlayerActivity.channelIntent(this, it.id, currentGroup().id, currentGroup().id == "fav")) } }
        binding.schedule.layoutManager = LinearLayoutManager(this)
        binding.schedule.adapter = scheduleAdapter
        channelAdapter = ChannelAdapter(epg, lifecycleScope, onClick = { channel ->
            startActivity(PlayerActivity.channelIntent(this, channel.id, currentGroup().id, currentGroup().id == "fav"))
        }, onFocused = ::showSchedule)
        binding.guideChannels.layoutManager = LinearLayoutManager(this)
        binding.guideChannels.adapter = channelAdapter
        lifecycleScope.launch {
            groups = withContext(Dispatchers.IO) {
                buildList {
                    add(Category("*", getString(app.xtrmeplayer.R.string.all_channels), -2))
                    add(Category("fav", getString(app.xtrmeplayer.R.string.favourites), -1))
                    addAll(db.categories("live", hideAdult))
                }
            }
            val wanted = intent.getStringExtra(EXTRA_CATEGORY) ?: "*"
            groupIndex = groups.indexOfFirst { it.id == wanted }.coerceAtLeast(0)
            loadGroup()
        }
    }

    private fun currentGroup(): Category = groups.getOrElse(groupIndex) { Category("*", "", 0) }

    private fun cycleGroup(step: Int) {
        if (groups.isEmpty()) return
        groupIndex = (groupIndex + step + groups.size) % groups.size
        loadGroup()
    }

    private fun loadGroup() {
        val group = currentGroup()
        binding.groupButton.text = "${group.name}  \u25B8"
        lifecycleScope.launch {
            val channels = withContext(Dispatchers.IO) { db.channels(group.id, group.id == "fav", hideAdult) }
            channelAdapter.submitList(channels)
            binding.summary.text = "${channels.size} channels"
            scheduleJob?.cancel()
            if (channels.isEmpty()) {
                shown = null
                scheduleAdapter.submitList(emptyList())
                binding.scheduleTitle.text = group.name
                binding.scheduleSub.text = ""
                binding.scheduleEmpty.visibility = View.VISIBLE
                binding.scheduleEmpty.text = "No channels in this group."
                return@launch
            }
            showSchedule(channels.first())
            // Remote users expect to land on the channel list, not on a button.
            binding.guideChannels.scrollToPosition(0)
            binding.guideChannels.post { binding.guideChannels.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
        }
    }

    private fun showSchedule(channel: Channel) {
        shown = channel
        binding.scheduleTitle.text = channel.name
        scheduleJob?.cancel()
        scheduleJob = lifecycleScope.launch {
            delay(150) // skip the work while the user is still scrolling through channels
            val now = System.currentTimeMillis()
            val programmes = epg.schedule(channel, now - 60 * 60_000L, now + 24 * 60 * 60_000L)
            scheduleAdapter.submitList(programmes)
            binding.scheduleSub.text = if (programmes.isEmpty()) "" else "Now and next 24 hours  \u00B7  Select to watch"
            binding.scheduleEmpty.visibility = if (programmes.isEmpty()) View.VISIBLE else View.GONE
            binding.scheduleEmpty.text = "No guide information for this channel."
            binding.schedule.scrollToPosition(0)
        }
    }

    companion object {
        private const val EXTRA_CATEGORY = "category"
        fun intent(context: Context, categoryId: String) =
            Intent(context, GuideActivity::class.java).putExtra(EXTRA_CATEGORY, categoryId)
    }
}
