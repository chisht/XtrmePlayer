package app.xtrmeplayer.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.PlayerDb
import app.xtrmeplayer.databinding.ActivityHubBinding
import app.xtrmeplayer.work.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The main menu: where the app opens (unless set otherwise) and where Back from every section returns. */
class HubActivity : ThemedActivity() {
    private lateinit var binding: ActivityHubBinding
    private val prefs by lazy { AppPrefs(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHubBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val tiles = listOf(
            binding.hubLive to "live", binding.hubGuide to "guide", binding.hubMovies to "movies",
            binding.hubSeries to "series", binding.hubSearch to "search",
        )
        tiles.forEach { (tile, section) ->
            tile.scaleOnFocus(1.06f)
            tile.setOnClickListener { openSection(section) }
        }
        binding.hubRefresh.scaleOnFocus(1.06f)
        binding.hubRefresh.setOnClickListener {
            SyncWorker.refreshNow(this, replace = false) // an update that is already running carries on
            Toast.makeText(this, "Updating channels and guide. You can keep watching.", Toast.LENGTH_SHORT).show()
        }
        binding.hubSettings.scaleOnFocus(1.06f)
        binding.hubSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.hubProvider.scaleOnFocus(1.06f)
        binding.hubProvider.setOnClickListener { showProviderPicker(this) }
        // Back on the main menu leaves the app, so ask first: a second press within two seconds exits.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            private var firstPress = 0L
            override fun handleOnBackPressed() {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - firstPress < 2000) { isEnabled = false; onBackPressedDispatcher.onBackPressed(); return }
                firstPress = now
                Toast.makeText(this@HubActivity, "Press Back again to exit", Toast.LENGTH_SHORT).show()
            }
        })
        binding.hubLive.requestFocus()
        // Only the first time after the app starts: ask which provider (if that is switched on and there are several), then
        // go straight to Live TV or the last section if that is what was chosen.
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_FIRST_START, false)) {
            val proceed = {
                when (prefs.startIn) {
                    "live" -> openSection("live")
                    "last" -> openSection(prefs.lastSection)
                }
            }
            val providers = app.xtrmeplayer.data.CredentialStore(this).all()
            if (prefs.askProviderAtStart && providers.size > 1 && !intent.getBooleanExtra(EXTRA_PROVIDER_CHOSEN, false)) askProvider(providers, proceed)
            else proceed()
        }
    }

    private fun askProvider(providers: List<app.xtrmeplayer.data.Provider>, proceed: () -> Unit) {
        val active = app.xtrmeplayer.data.ProviderState.activeId(this)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Which provider?")
            .setItems(providers.map { (if (it.id == active) "\u2713  " else "") + it.name }.toTypedArray()) { _, which ->
                val picked = providers[which]
                if (picked.id == active) proceed() else app.xtrmeplayer.data.ProviderSwitch.activate(this, picked.id, chosenAtStart = true)
            }
            .setOnCancelListener { proceed() } // Back keeps the provider that was in use
            .show()
    }

    override fun onResume() {
        super.onResume()
        SharedStream.release() // nothing plays on the main menu; a stream given back on the way here would be heard for seconds
        // The provider tile only exists when there is more than one provider to choose from.
        val providers = app.xtrmeplayer.data.CredentialStore(this).all()
        binding.hubProvider.visibility = if (providers.size > 1) View.VISIBLE else View.GONE
        providers.firstOrNull { it.id == app.xtrmeplayer.data.ProviderState.activeId(this) }?.let { binding.hubProvider.text = "Provider\n${it.name}" }
        lifecycleScope.launch {
            binding.hubStatus.text = withContext(Dispatchers.IO) {
                val db = PlayerDb.get(this@HubActivity)
                val last = db.lastSync()
                if (last == 0L) "Not updated yet. Choose Refresh."
                else "Updated ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(last))}"
            }
        }
    }

    private fun openSection(section: String) {
        if (section != "search") prefs.lastSection = section
        startActivity(when (section) {
            "guide" -> GuideActivity.intent(this, prefs.lastGroupId.ifBlank { "*" }, prefs.lastChannelId.ifBlank { null }) // the group and the channel last played
            "search" -> SearchActivity.intent(this)
            else -> MainActivity.intent(this, section)
        })
    }

    companion object {
        const val EXTRA_FIRST_START = "first_start"
        const val EXTRA_PROVIDER_CHOSEN = "provider_chosen"

        /** Show the main menu, closing every screen opened above it. */
        fun open(context: Context) {
            context.startActivity(Intent(context, HubActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }
}
