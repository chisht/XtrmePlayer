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
import app.xtrmeplayer.data.Credentials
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
        binding.clearReport.setOnClickListener { CrashLog.clear(this); showReport() }
        binding.close.setOnClickListener { finish() }
    }

    private fun showReport() {
        binding.problemReport.text = CrashLog.read(this).ifBlank { "Nothing recorded. If the app crashes or an update fails, the details are saved here." }
    }
}
