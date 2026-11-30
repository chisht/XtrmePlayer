package app.xtrmeplayer.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.xtrmeplayer.R
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.data.Programme
import app.xtrmeplayer.databinding.ActivityGuideBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GuideActivity : AppCompatActivity() {
    private lateinit var binding: ActivityGuideBinding
    private val db by lazy { PlayerDb.get(this) }
    private var channels = listOf<Channel>()
    private var start = 0L
    private val slotMs = 30 * 60_000L
    private val slotWidth by lazy { (220 * resources.displayMetrics.density).toInt() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGuideBinding.inflate(layoutInflater)
        setContentView(binding.root)
        start = System.currentTimeMillis() / slotMs * slotMs - slotMs
        binding.close.setOnClickListener { finish() }
        binding.guideRows.layoutManager = LinearLayoutManager(this)
        lifecycleScope.launch {
            channels = withContext(Dispatchers.IO) { db.channels(hideAdult = AppPrefs(this@GuideActivity).hideAdult) }
            binding.guideRows.adapter = GuideAdapter()
            buildHeader()
            binding.summary.text = "${channels.size} channels  ·  Select a current programme to watch"
            binding.guideScroll.viewTreeObserver.addOnGlobalLayoutListener {
                val offset = ((System.currentTimeMillis() - start) / slotMs.toFloat() * slotWidth).toInt() - binding.guideScroll.width / 3
                binding.guideScroll.scrollTo(offset.coerceAtLeast(0), 0)
                binding.headerScroll.scrollTo(offset.coerceAtLeast(0), 0)
            }
        }
        binding.guideScroll.viewTreeObserver.addOnScrollChangedListener {
            binding.headerScroll.scrollTo(binding.guideScroll.scrollX, 0)
        }
    }

    private fun buildHeader() {
        binding.timeHeader.removeAllViews()
        for (index in 0 until 48) {
            val view = TextView(this).apply {
                text = time(start + index * slotMs)
                width = slotWidth
                gravity = Gravity.CENTER
                setTextColor(resources.getColor(R.color.text_secondary, theme))
                textSize = 14f
            }
            binding.timeHeader.addView(view)
        }
    }

    inner class GuideAdapter : RecyclerView.Adapter<GuideAdapter.Holder>() {
        inner class Holder(val root: LinearLayout) : RecyclerView.ViewHolder(root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val root = LinearLayout(this@GuideActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (76 * resources.displayMetrics.density).toInt())
            }
            return Holder(root)
        }

        override fun getItemCount() = channels.size
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val channel = channels[position]
            holder.root.removeAllViews()
            val end = start + 48 * slotMs
            val programmes = db.programmes(channel.epgId, start, end)
            var cursor = start
            for (programme in programmes) {
                if (programme.start > cursor) addBlock(holder.root, channel, null, cursor, programme.start)
                addBlock(holder.root, channel, programme, programme.start.coerceAtLeast(start), programme.stop.coerceAtMost(end))
                cursor = programme.stop
            }
            if (cursor < end) addBlock(holder.root, channel, null, cursor, end)
        }

        private fun addBlock(parent: LinearLayout, channel: Channel, programme: Programme?, from: Long, to: Long) {
            if (to <= from) return
            val duration = (to - from).coerceAtLeast(1)
            val view = TextView(this@GuideActivity).apply {
                text = programme?.title ?: channel.name
                width = (duration / slotMs.toFloat() * slotWidth).toInt().coerceAtLeast(1)
                height = ViewGroup.LayoutParams.MATCH_PARENT
                gravity = Gravity.CENTER_VERTICAL
                setPadding(14, 4, 14, 4)
                textSize = 14f
                maxLines = 2
                setTextColor(Color.WHITE)
                val current = programme != null && programme.start <= System.currentTimeMillis() && programme.stop > System.currentTimeMillis()
                setBackgroundResource(if (current) R.drawable.guide_block_current else R.drawable.guide_block)
                isFocusable = true
                isClickable = true
                setOnClickListener { startActivity(PlayerActivity.channelIntent(this@GuideActivity, channel.id, "*", false)) }
                setOnFocusChangeListener { v, focused ->
                    if (focused) binding.summary.text = programme?.let { "${channel.name}  ·  ${time(it.start)}–${time(it.stop)}  ${it.title}" } ?: channel.name
                }
            }
            val margin = LinearLayout.LayoutParams(view.width, ViewGroup.LayoutParams.MATCH_PARENT).apply { marginEnd = 2 }
            parent.addView(view, margin)
        }
    }
}
