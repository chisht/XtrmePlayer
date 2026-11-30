package app.xtrmeplayer.ui

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.EpgRepository
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.databinding.ActivityGuideBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Channels on the left; the focused channel's upcoming programmes on the right. */
class GuideActivity : AppCompatActivity() {
    private lateinit var binding: ActivityGuideBinding
    private val db by lazy { PlayerDb.get(this) }
    private val epg by lazy { EpgRepository.get(this) }
    private lateinit var scheduleAdapter: ProgrammeAdapter
    private var scheduleJob: Job? = null
    private var shown: Channel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGuideBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.close.setOnClickListener { finish() }
        scheduleAdapter = ProgrammeAdapter { _ -> shown?.let { startActivity(PlayerActivity.channelIntent(this, it.id, "*", false)) } }
        binding.schedule.layoutManager = LinearLayoutManager(this)
        binding.schedule.adapter = scheduleAdapter
        val adapter = ChannelAdapter(epg, lifecycleScope, onClick = { channel ->
            startActivity(PlayerActivity.channelIntent(this, channel.id, "*", false))
        }, onFocused = ::showSchedule)
        binding.guideChannels.layoutManager = LinearLayoutManager(this)
        binding.guideChannels.adapter = adapter
        lifecycleScope.launch {
            val channels = withContext(Dispatchers.IO) { db.channels(hideAdult = AppPrefs(this@GuideActivity).hideAdult) }
            adapter.submitList(channels)
            binding.summary.text = "${channels.size} channels"
            channels.firstOrNull()?.let { showSchedule(it) }
            // Remote users expect to land on the channel list, not on the Back button.
            binding.guideChannels.post { binding.guideChannels.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
            if (channels.isEmpty()) binding.scheduleEmpty.apply { visibility = View.VISIBLE; text = "No channels yet. Refresh from the home screen." }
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
            binding.scheduleSub.text = if (programmes.isEmpty()) "" else "Now and next 24 hours  ·  Select to watch"
            binding.scheduleEmpty.visibility = if (programmes.isEmpty()) View.VISIBLE else View.GONE
            binding.scheduleEmpty.text = "No guide information for this channel."
            binding.schedule.scrollToPosition(0)
        }
    }
}
