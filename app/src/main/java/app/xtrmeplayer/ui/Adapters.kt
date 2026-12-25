package app.xtrmeplayer.ui

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.xtrmeplayer.R
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import app.xtrmeplayer.data.Category
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.EpgRepository
import app.xtrmeplayer.data.MediaItem
import app.xtrmeplayer.data.Programme
import app.xtrmeplayer.databinding.RowCategoryBinding
import app.xtrmeplayer.databinding.RowChannelBinding
import app.xtrmeplayer.databinding.RowMediaBinding
import app.xtrmeplayer.databinding.RowProgrammeBinding
import coil.load
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CategoryAdapter(private val onClick: (Category) -> Unit, private val onOptions: ((Category) -> Unit)? = null) : ListAdapter<Category, CategoryAdapter.Holder>(diff<Category>(
    { old, new -> old.id == new.id }, { old, new -> old == new },
)) {
    var selected = "*"
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(RowCategoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)).also { it.itemView.scaleOnFocus(1.03f) }
    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        holder.binding.title.text = item.name
        val isSelected = item.id == selected
        holder.itemView.isSelected = isSelected
        holder.binding.title.setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
        holder.itemView.setOnClickListener {
            val previous = currentList.indexOfFirst { it.id == selected }
            selected = item.id
            if (previous >= 0) notifyItemChanged(previous)
            holder.bindingAdapterPosition.takeIf { it >= 0 }?.let(::notifyItemChanged)
            onClick(item)
        }
        onOptions?.let { open -> holder.itemView.onOptions { open(item) } }
    }
    class Holder(val binding: RowCategoryBinding) : RecyclerView.ViewHolder(binding.root)
}

class ChannelAdapter(
    private val epg: EpgRepository,
    private val scope: LifecycleCoroutineScope,
    private val onClick: (Channel) -> Unit,
    private val onOptions: (Channel) -> Unit = {},
    private val onFocused: ((Channel) -> Unit)? = null,
) : ListAdapter<Channel, ChannelAdapter.Holder>(diff<Channel>({ a, b -> a.id == b.id }, { a, b -> a == b })) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(RowChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        val b = holder.binding
        b.number.text = if (item.number > 0) item.number.toString() else ""
        b.title.text = item.name
        b.logo.load(item.logo) { placeholder(R.drawable.logo_tile); error(R.drawable.logo_tile); crossfade(true) }
        b.favourite.text = if (item.favourite) "★" else ""
        val badge = app.xtrmeplayer.data.Catchup.badge(item)
        b.catchup.text = badge.orEmpty()
        b.catchup.visibility = if (badge != null) android.view.View.VISIBLE else android.view.View.GONE
        // What is on now: from memory when it is there, otherwise looked up off the main thread. Looking it up while binding
        // (a database query per row) is what made fast scrolling through a long list crawl while the guide was filling in.
        holder.job?.cancel()
        holder.boundId = item.id
        val known = epg.cachedNowNext(item)
        if (known != null) showProgramme(holder, known)
        else {
            showProgramme(holder, null, pending = true)
            holder.job = scope.launch {
                val list = withContext(Dispatchers.IO) { epg.loadNowNext(item) }
                if (holder.boundId == item.id) showProgramme(holder, list)
                // A channel the XMLTV guide knows nothing about: ask the provider, but only for rows that stay on screen.
                if (list.isEmpty() && epg.canFetch(item)) {
                    delay(500)
                    epg.request(scope, item) {
                        val index = currentList.indexOfFirst { it.id == item.id }
                        if (index >= 0) notifyItemChanged(index, PAYLOAD_EPG)
                    }
                }
            }
        }
        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.onOptions { onOptions(item) }
        holder.itemView.scaleOnFocus { _, focused ->
            // A long name that does not fit scrolls while the row is focused (a marquee only runs on a selected view).
            b.title.isSelected = focused
            b.programme.isSelected = focused
            if (focused) onFocused?.invoke(item)
        }
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_EPG)) showProgramme(holder, epg.cachedNowNext(getItem(position)) ?: epg.nowNext(getItem(position))) else super.onBindViewHolder(holder, position, payloads)
    }

    override fun onViewRecycled(holder: Holder) {
        holder.job?.cancel()
        super.onViewRecycled(holder)
    }

    private fun showProgramme(holder: Holder, listing: List<app.xtrmeplayer.data.Programme>?, pending: Boolean = false) {
        val b = holder.binding
        val now = System.currentTimeMillis()
        val current = listing?.firstOrNull()
        if (current == null) {
            b.programme.text = if (pending) "" else "No programme information"
            b.programme.setTextColor(b.programme.context.themeColor(R.attr.xpTextMuted))
            b.progress.visibility = View.INVISIBLE
        } else {
            b.programme.text = "${time(current.start)}  ${current.title}"
            b.programme.setTextColor(b.programme.context.themeColor(R.attr.xpTextSecondary))
            val live = current.start <= now
            b.progress.visibility = if (live) View.VISIBLE else View.INVISIBLE
            b.progress.progress = progressPercent(current, now)
        }
    }

    class Holder(val binding: RowChannelBinding) : RecyclerView.ViewHolder(binding.root) {
        var job: kotlinx.coroutines.Job? = null
        var boundId = ""
    }
    private companion object { const val PAYLOAD_EPG = "epg" }
}

/** Marks for the movies grid: a tick when watched, a play mark when partly watched. */
private fun watchMark(state: app.xtrmeplayer.data.WatchState?): String = when {
    state == null -> ""
    state.watched -> "\u2713 "
    app.xtrmeplayer.data.WatchProgress.inProgress(state) -> "\u25B6 "
    else -> ""
}

class MediaAdapter(
    private val onClick: (MediaItem) -> Unit,
    private val onOptions: (MediaItem) -> Unit = {},
    private val onFocused: ((Int) -> Unit)? = null,
) : ListAdapter<MediaItem, MediaAdapter.Holder>(diff<MediaItem>(
    { a, b -> a.id == b.id }, { a, b -> a == b },
)) {
    /** What has been watched, by movie id. */
    var watch: Map<String, app.xtrmeplayer.data.WatchState> = emptyMap()
        private set

    /** Updates the marks, redrawing only the rows that changed (so focus stays where it is). */
    fun setWatch(new: Map<String, app.xtrmeplayer.data.WatchState>) {
        val old = watch
        watch = new
        currentList.forEachIndexed { index, item -> if (old[item.id] != new[item.id]) notifyItemChanged(index) }
    }

    /** True: one wide row per title with its rating and plot; false: the poster grid. */
    var listMode = false
    /** Poster size in the grid: 1.0 small, bigger values for the big and bigger layouts (fewer columns, taller cards). */
    var posterScale = 1.0f

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val inflater = LayoutInflater.from(parent.context)
        val view = inflater.inflate(if (listMode) R.layout.row_media_list else R.layout.row_media, parent, false)
        if (!listMode && posterScale != 1.0f) {
            val density = parent.resources.displayMetrics.density
            view.layoutParams = view.layoutParams.apply { height = (226 * posterScale * density).toInt() }
            view.findViewById<android.view.View>(R.id.image).let { image -> image.layoutParams = image.layoutParams.apply { height = (160 * posterScale * density).toInt() } }
            view.findViewById<android.widget.TextView>(R.id.title).textSize = 12f * minOf(posterScale, 1.4f)
        }
        return Holder(RowMediaBinding.bind(view))
    }
    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        holder.itemView.findViewById<android.widget.TextView>(R.id.info)?.text =
            listOf(item.rating.takeIf { it.isNotBlank() && it != "0" }?.let { "\u2605 $it" }, item.plot.takeIf { it.isNotBlank() }).filterNotNull().joinToString("\n")
        holder.itemView.scaleOnFocus(if (listMode) 1.02f else 1.06f) { _, focused -> if (focused) holder.bindingAdapterPosition.takeIf { it >= 0 }?.let { onFocused?.invoke(it) } }
        holder.itemView.onOptions { onOptions(item) }
        holder.binding.title.text = watchMark(watch[item.id]) + item.name
        holder.binding.image.load(item.image) { placeholder(R.drawable.poster_placeholder); error(R.drawable.poster_placeholder); crossfade(true) }
        holder.itemView.setOnClickListener { onClick(item) }
    }
    class Holder(val binding: RowMediaBinding) : RecyclerView.ViewHolder(binding.root)
}

/** One programme in the guide's schedule pane. */
class ProgrammeAdapter(private val onClick: (Programme) -> Unit, private val onOptions: ((Programme) -> Unit)? = null) : ListAdapter<Programme, ProgrammeAdapter.Holder>(diff<Programme>(
    { a, b -> a.start == b.start && a.channelId == b.channelId }, { a, b -> a == b },
)) {
    /** Programmes that started at or after this can be replayed from the provider's archive (Long.MAX_VALUE: none). */
    var replayFrom: Long = Long.MAX_VALUE
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(RowProgrammeBinding.inflate(LayoutInflater.from(parent.context), parent, false)).also { it.itemView.scaleOnFocus(1.02f) }
    override fun onBindViewHolder(holder: Holder, position: Int) {
        val p = getItem(position)
        val b = holder.binding
        val now = System.currentTimeMillis()
        val live = p.start <= now && p.stop > now
        b.time.text = "${time(p.start)} – ${time(p.stop)}"
        b.title.text = p.title
        b.description.text = p.description
        b.description.visibility = if (p.description.isBlank()) View.GONE else View.VISIBLE
        val replay = !live && p.start <= now && p.start >= replayFrom
        b.nowBadge.text = if (replay) "REPLAY" else "NOW"
        b.nowBadge.visibility = if (live || replay) View.VISIBLE else View.GONE
        b.progress.visibility = if (live) View.VISIBLE else View.GONE
        b.progress.progress = progressPercent(p, now)
        holder.itemView.isSelected = live
        holder.itemView.setOnClickListener { onClick(p) }
        onOptions?.let { open -> holder.itemView.onOptions { open(p) } }
    }
    class Holder(val binding: RowProgrammeBinding) : RecyclerView.ViewHolder(binding.root)
}

fun time(timestamp: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))

fun progressPercent(p: Programme, now: Long): Int {
    val length = (p.stop - p.start).coerceAtLeast(1)
    return (((now - p.start) * 100) / length).toInt().coerceIn(0, 100)
}

private fun <T> diff(id: (T, T) -> Boolean, same: (T, T) -> Boolean) = object : DiffUtil.ItemCallback<T>() {
    override fun areItemsTheSame(oldItem: T & Any, newItem: T & Any) = id(oldItem, newItem)
    override fun areContentsTheSame(oldItem: T & Any, newItem: T & Any) = same(oldItem, newItem)
}
