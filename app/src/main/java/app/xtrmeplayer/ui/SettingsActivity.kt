package app.xtrmeplayer.ui

import android.content.Intent
import app.xtrmeplayer.data.PlayerDb
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.lifecycleScope
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import app.xtrmeplayer.data.AppPrefs
import app.xtrmeplayer.data.BuildInfo
import app.xtrmeplayer.data.CrashLog
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.ConnectionGate
import app.xtrmeplayer.data.ConnectionTest
import app.xtrmeplayer.data.Credentials
import app.xtrmeplayer.net.XtreamClient
import android.view.View
import app.xtrmeplayer.databinding.ActivitySettingsBinding
import app.xtrmeplayer.work.SyncWorker

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private val store by lazy { CredentialStore(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val credentials = store.load()
        binding.server.setText(credentials.server); binding.username.setText(credentials.username)
        binding.password.setText(credentials.password); binding.userAgent.setText(credentials.userAgent)
        val prefs = AppPrefs(this)
        binding.hideAdult.isChecked = prefs.hideAdult
        binding.hideAdult.setOnCheckedChangeListener { _, checked -> prefs.hideAdult = checked }
        binding.previewSwitch.isChecked = prefs.previewOnFocus
        binding.previewSwitch.setOnCheckedChangeListener { _, checked -> prefs.previewOnFocus = checked }
        binding.save.setOnClickListener {
            store.save(Credentials(binding.server.text.toString(), binding.username.text.toString(), binding.password.text.toString(), binding.userAgent.text.toString()))
            SyncWorker.schedule(this); SyncWorker.refreshNow(this)
            Toast.makeText(this, "Saved. Refresh queued.", Toast.LENGTH_SHORT).show(); finish()
        }
        binding.signOut.setOnClickListener {
            store.clear()
            startActivity(Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        binding.connTest.setOnClickListener { runConnectionTest() }
        refreshAdaptSwitch()
        binding.adaptSwitch.setOnCheckedChangeListener { _, checked -> prefs.adaptToLimit = checked }
        showReport()
        binding.buildInfo.text = BuildInfo.describe(this)
        lifecycleScope.launch {
            binding.syncInfo.text = withContext(Dispatchers.IO) {
                val db = PlayerDb.get(this@SettingsActivity)
                val last = db.lastSync()
                if (last == 0L) "Not updated yet"
                else "Updated ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(last))}  ·  Guide: ${db.meta("epg_status").ifBlank { "not downloaded yet" }}" +
                    db.meta("sync_warnings").let { if (it.isNotBlank()) "  ·  Could not load $it" else "" }
            }
        }
        showHidden(prefs)
        binding.unhide.setOnClickListener {
            val count = prefs.hiddenChannels.size + prefs.hiddenGroups.size
            if (count == 0) { Toast.makeText(this, "Nothing is hidden. Hold OK on a channel or group to hide it.", Toast.LENGTH_LONG).show(); return@setOnClickListener }
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Show everything again?")
                .setMessage("${prefs.hiddenChannels.size} channels and ${prefs.hiddenGroups.size} groups are hidden.")
                .setPositiveButton("Show all") { _, _ -> prefs.hiddenChannels = emptySet(); prefs.hiddenGroups = emptySet(); showHidden(prefs) }
                .setNegativeButton("Cancel", null)
                .show()
        }
        binding.clearReport.setOnClickListener { CrashLog.clear(this); showReport() }
        binding.close.setOnClickListener { finish() }
    }

    /** Opens one stream for about a minute and watches whether the provider's connection count moves. */
    private fun runConnectionTest() {
        val saved = store.load()
        if (!saved.configured) return
        binding.connTest.isEnabled = false
        binding.connResult.visibility = View.VISIBLE
        binding.connResult.text = "Close every other player on this account first (other apps, other devices), or the numbers cannot be trusted."
        lifecycleScope.launch {
            val channel = withContext(Dispatchers.IO) { PlayerDb.get(this@SettingsActivity).firstChannelId() }
            val result = if (channel == null) null else try {
                ConnectionTest(XtreamClient(saved)).run(channel, { binding.connResult.text = it })
            } catch (e: Exception) { app.xtrmeplayer.data.ConnectionResult(false, "Test could not finish: ${e.message}") }
            binding.connResult.text = if (result == null) "No channels yet. Press Refresh on the home screen first."
            else (if (result.passed) "Test passed. " else "Test failed. ") + result.text
            binding.connTest.isEnabled = true
            val prefs = AppPrefs(this@SettingsActivity)
            prefs.connTestKey = if (result?.passed == true) ConnectionGate.key(saved) else ""
            if (result?.passed != true) prefs.adaptToLimit = false
            refreshAdaptSwitch()
        }
    }

    /** The switch only works once the test passed for the saved server and login. */
    private fun refreshAdaptSwitch() {
        val prefs = AppPrefs(this)
        val passed = prefs.connTestKey == ConnectionGate.key(store.load())
        binding.adaptSwitch.isEnabled = passed
        binding.adaptSwitch.setOnCheckedChangeListener(null)
        binding.adaptSwitch.isChecked = passed && prefs.adaptToLimit
        binding.adaptSwitch.setOnCheckedChangeListener { _, checked -> prefs.adaptToLimit = checked }
    }

    private fun showHidden(prefs: AppPrefs) {
        val count = prefs.hiddenChannels.size + prefs.hiddenGroups.size
        binding.unhide.text = if (count == 0) "Hidden channels and groups" else "Hidden channels and groups ($count)"
    }

    private fun showReport() {
        binding.problemReport.text = CrashLog.read(this).ifBlank { "Nothing recorded. If the app crashes or an update fails, the details are saved here." }
    }
}
