package app.xtrmeplayer.ui

import android.content.Intent
import android.os.Bundle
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
import app.xtrmeplayer.data.Channel
import app.xtrmeplayer.data.MediaItem
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.data.SyncManager
import app.xtrmeplayer.databinding.ActivityMainBinding
import app.xtrmeplayer.work.SyncWorker
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private val db by lazy { PlayerDb.get(this) }
    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var mediaAdapter: MediaAdapter
    private var mode = "live"
    private var categoryId = "*"
    private var categories = listOf<Category>()
    private val prefs by lazy { AppPrefs(this) }
    private var currentTab = 0
    private var restoringTab = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        categoryAdapter = CategoryAdapter { selectCategory(it.id) }
        channelAdapter = ChannelAdapter(db, ::playChannel, ::toggleFavourite)
        mediaAdapter = MediaAdapter(::openMedia)
        binding.categories.layoutManager = LinearLayoutManager(this)
        binding.categories.adapter = categoryAdapter
        binding.items.layoutManager = LinearLayoutManager(this)
        binding.items.adapter = channelAdapter
        binding.refresh.setOnClickListener { refresh() }
        binding.settings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        listOf(R.string.live_tv, R.string.guide, R.string.movies, R.string.series).forEach {
            binding.modeTabs.addTab(binding.modeTabs.newTab().setText(it))
        }
        binding.modeTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (restoringTab) return
                when (tab.position) {
                    0 -> { currentTab = 0; selectMode("live") }
                    1 -> openGuide()
                    2 -> { currentTab = 2; selectMode("movies") }
                    3 -> { currentTab = 3; selectMode("series") }
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) {
                if (tab.position == 1) openGuide()
            }
        })
        WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData(SyncWorker.MANUAL).observe(this) { infos ->
            val state = infos?.firstOrNull()?.state ?: return@observe
            when (state) {
                WorkInfo.State.RUNNING -> binding.status.setText(R.string.updating_detail)
                WorkInfo.State.SUCCEEDED, WorkInfo.State.FAILED -> loadData()
                else -> Unit
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Coming back from the guide: put the highlighted tab back on what is actually shown.
        if (binding.modeTabs.selectedTabPosition != currentTab) {
            restoringTab = true
            binding.modeTabs.getTabAt(currentTab)?.select()
            restoringTab = false
        }
        loadData()
    }

    private fun openGuide() = startActivity(Intent(this, GuideActivity::class.java))

    private fun selectMode(value: String) {
        mode = value; categoryId = "*"
        loadData()
    }

    private fun selectCategory(value: String) {
        categoryId = value
        loadItems()
    }

    private fun loadData() {
        lifecycleScope.launch {
            val (loadedCategories, lastSync) = withContext(Dispatchers.IO) {
                db.categories(if (mode == "movies") "vod" else mode, prefs.hideAdult) to db.lastSync()
            }
            categories = buildList {
                if (mode == "live") {
                    add(Category("*", getString(R.string.all_channels), -2))
                    add(Category("fav", getString(R.string.favourites), -1))
                } else add(Category("*", "All", -1))
                addAll(loadedCategories)
            }
            if (categories.none { it.id == categoryId }) categoryId = "*"
            categoryAdapter.selected = categoryId
            categoryAdapter.submitList(categories)
            val guide = withContext(Dispatchers.IO) { db.meta("epg_status") }
            binding.status.text = if (lastSync == 0L) getString(R.string.no_items)
                else "Updated ${time(lastSync)}  ·  Guide: ${guide.ifBlank { "not downloaded yet" }}  ·  Hold Select on a channel to favourite it"
            loadItems()
        }
    }

    private fun loadItems() {
        lifecycleScope.launch {
            if (mode == "live") {
                val channels = withContext(Dispatchers.IO) { db.channels(categoryId, categoryId == "fav", prefs.hideAdult) }
                binding.items.layoutManager = LinearLayoutManager(this@MainActivity)
                binding.items.adapter = channelAdapter
                channelAdapter.submitList(channels)
            } else {
                val media = withContext(Dispatchers.IO) { db.media(mode, categoryId, prefs.hideAdult) }
                binding.items.layoutManager = GridLayoutManager(this@MainActivity, 5)
                binding.items.adapter = mediaAdapter
                mediaAdapter.submitList(media)
            }
        }
    }

    private fun playChannel(channel: Channel) {
        startActivity(PlayerActivity.channelIntent(this, channel.id, categoryId, categoryId == "fav"))
    }

    private fun toggleFavourite(channel: Channel) {
        lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) { db.toggleFavourite(channel.id) }
            Toast.makeText(this@MainActivity, if (added) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
            loadItems()
        }
    }

    private fun openMedia(item: MediaItem) {
        if (mode == "series") startActivity(SeriesActivity.intent(this, item.id, item.name))
        else startActivity(PlayerActivity.mediaIntent(this, item.id))
    }

    private fun refresh() {
        binding.refresh.isEnabled = false
        binding.status.setText(R.string.connecting)
        lifecycleScope.launch {
            try {
                val counts = SyncManager(this@MainActivity).refresh()
                binding.status.text = "${counts.live} channels  ·  ${counts.movies} movies  ·  ${counts.series} series"
                loadData()
            } catch (e: Exception) {
                binding.status.text = e.message ?: "Refresh failed"
            } finally { binding.refresh.isEnabled = true }
        }
    }
}
