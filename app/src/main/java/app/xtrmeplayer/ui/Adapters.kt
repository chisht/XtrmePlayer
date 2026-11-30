package app.xtrmeplayer.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.xtrmeplayer.R
import app.xtrmeplayer.data.Category
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.MediaItem
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.databinding.RowCategoryBinding
import app.xtrmeplayer.databinding.RowChannelBinding
import app.xtrmeplayer.databinding.RowMediaBinding
import coil.load
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CategoryAdapter(private val onClick: (Category) -> Unit) : ListAdapter<Category, CategoryAdapter.Holder>(diff<Category>(
    { old, new -> old.id == new.id }, { old, new -> old == new },
)) {
    var selected = "*"
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(RowCategoryBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        holder.binding.title.text = item.name
        val isSelected = item.id == selected
        holder.itemView.isSelected = isSelected
        holder.binding.title.setTypeface(null, if (isSelected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        holder.itemView.setOnClickListener {
            val previous = currentList.indexOfFirst { it.id == selected }
            selected = item.id
            if (previous >= 0) notifyItemChanged(previous)
            holder.bindingAdapterPosition.takeIf { it >= 0 }?.let(::notifyItemChanged)
            onClick(item)
        }
    }
    class Holder(val binding: RowCategoryBinding) : RecyclerView.ViewHolder(binding.root)
}

class ChannelAdapter(
    private val db: PlayerDb,
    private val onClick: (Channel) -> Unit,
    private val onLongClick: (Channel) -> Unit,
) : ListAdapter<Channel, ChannelAdapter.Holder>(diff<Channel>({ a, b -> a.id == b.id }, { a, b -> a == b })) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(RowChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        holder.binding.number.text = if (item.number > 0) item.number.toString() else ""
        holder.binding.title.text = item.name
        holder.binding.logo.load(item.logo) { placeholder(R.drawable.poster_placeholder); error(R.drawable.poster_placeholder); crossfade(true) }
        holder.binding.favourite.text = if (item.favourite) "★" else ""
        val programmes = db.nowNext(item.epgId)
        holder.binding.programme.text = programmes.firstOrNull()?.let {
            "${time(it.start)}  ${it.title}"
        } ?: "No programme information"
        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener { onLongClick(item); true }
    }
    class Holder(val binding: RowChannelBinding) : RecyclerView.ViewHolder(binding.root)
}

class MediaAdapter(private val onClick: (MediaItem) -> Unit) : ListAdapter<MediaItem, MediaAdapter.Holder>(diff<MediaItem>(
    { a, b -> a.id == b.id }, { a, b -> a == b },
)) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(RowMediaBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        holder.binding.title.text = item.name
        holder.binding.image.load(item.image) { placeholder(R.drawable.poster_placeholder); error(R.drawable.poster_placeholder); crossfade(true) }
        holder.itemView.setOnClickListener { onClick(item) }
    }
    class Holder(val binding: RowMediaBinding) : RecyclerView.ViewHolder(binding.root)
}

fun time(timestamp: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))

private fun <T> diff(id: (T, T) -> Boolean, same: (T, T) -> Boolean) = object : DiffUtil.ItemCallback<T>() {
    override fun areItemsTheSame(oldItem: T & Any, newItem: T & Any) = id(oldItem, newItem)
    override fun areContentsTheSame(oldItem: T & Any, newItem: T & Any) = same(oldItem, newItem)
}
