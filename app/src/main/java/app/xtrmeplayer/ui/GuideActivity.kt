package app.xtrmeplayer.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.Category
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.EpgRepository
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.data.Programme
import app.xtrmeplayer.databinding.ActivityGuideBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The TV grid for one group, with the programme details and a mini player along the bottom. */
class GuideActivity : AppCompatActivity(), GuideGridView.Listener {
    private lateinit var binding: ActivityGuideBinding
    private lateinit var mini: MiniPlayer
    private val db by lazy { PlayerDb.get(this) }
    private val epg by lazy { EpgRepository.get(this) }
    private val hideAdult by lazy { AppPrefs(this).hideAdult }
    private var groups = listOf<Category>()
    private var groupIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGuideBinding.inflate(layoutInflater)
        setContentView(binding.root)
        mini = MiniPlayer(this, binding.guideMini, binding.guideMiniHint)
        binding.close.setOnClickListener { finish() }
        binding.groupButton.scaleOnFocus(1.05f)
        binding.close.scaleOnFocus(1.05f)
        binding.groupButton.setOnClickListener { cycleGroup(1) }
        binding.groupButton.setOnLongClickListener { cycleGroup(-1); true }
        binding.grid.bind(lifecycleScope, this) { channel, from, to -> epg.schedule(channel, from, to) }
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

    override fun onStart() {
        super.onStart()
        mini.resume()
    }

    override fun onStop() {
        super.onStop()
        mini.release() // free the connection whenever the guide is left
    }

    private fun currentGroup(): Category = groups.getOrElse(groupIndex) { Category("*", "", 0) }

    private fun cycleGroup(step: Int) {
        if (groups.isEmpty()) return
        groupIndex = (groupIndex + step + groups.size) % groups.size
        loadGroup()
    }

    private fun loadGroup() {
        val group = currentGroup()
        binding.groupButton.text = "${group.name}  ▸"
        lifecycleScope.launch {
            val channels = withContext(Dispatchers.IO) { db.channels(group.id, group.id == "fav", hideAdult) }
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

    override fun onSelectionChanged(channel: Channel, programme: Programme?) {
        val number = if (channel.number > 0) "${channel.number}  " else ""
        binding.guideTitle.text = programme?.title ?: "No guide information"
        binding.guideTime.text = number + channel.name + (programme?.let { "  ·  ${time(it.start)}–${time(it.stop)}" } ?: "")
        binding.guidePlot.text = programme?.description.orEmpty()
        // Spoken/screen-reader description of the grid, which draws everything itself.
        binding.grid.contentDescription = "TV guide. ${channel.name}. ${binding.guideTitle.text}"
    }

    override fun onActivate(channel: Channel, programme: Programme?) {
        val now = System.currentTimeMillis()
        if (programme != null && programme.start > now) {
            Toast.makeText(this, "Starts at ${time(programme.start)}. Select a programme that is on now to watch ${channel.name}.", Toast.LENGTH_LONG).show()
            return
        }
        // Like Live TV: OK plays the channel in the mini player; OK again on the playing channel is full screen.
        if (mini.active && mini.channel?.id == channel.id) {
            mini.release()
            startActivity(PlayerActivity.channelIntent(this, channel.id, currentGroup().id, currentGroup().id == "fav"))
        } else {
            mini.play(channel)
        }
    }

    companion object {
        private const val EXTRA_CATEGORY = "category"
        fun intent(context: Context, categoryId: String) =
            Intent(context, GuideActivity::class.java).putExtra(EXTRA_CATEGORY, categoryId)
    }
}
