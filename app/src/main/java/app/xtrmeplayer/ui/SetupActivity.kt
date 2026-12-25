package app.xtrmeplayer.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.Credentials
import app.xtrmeplayer.data.ProviderSwitch
import app.xtrmeplayer.data.SyncManager
import app.xtrmeplayer.databinding.ActivitySetupBinding
import app.xtrmeplayer.net.XtreamClient
import app.xtrmeplayer.work.SyncWorker
import kotlinx.coroutines.launch

class SetupActivity : ThemedActivity() {
    private lateinit var binding: ActivitySetupBinding
    private val store by lazy { CredentialStore(this) }
    private var addMode = false
    private var playlist = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        addMode = intent.getBooleanExtra(EXTRA_ADD, false)
        if (!addMode && store.load().configured) { openMain(); return }
        binding = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.userAgent.setText(app.xtrmeplayer.data.UserAgent.default(this))
        if (addMode) binding.providerNameLayout.visibility = View.VISIBLE
        binding.connect.setOnClickListener { connect() }
        binding.providerType.setOnClickListener { playlist = !playlist; showType() }
    }

    /** Xtream login (server, username, password) or a playlist link (M3U, with an optional guide link). */
    private fun showType() {
        binding.providerType.text = "Type: " + (if (playlist) "Playlist link (M3U)" else "Xtream login") + "   (press to change)"
        binding.usernameLayout.visibility = if (playlist) View.GONE else View.VISIBLE
        binding.passwordLayout.visibility = if (playlist) View.GONE else View.VISIBLE
        binding.epgLayout.visibility = if (playlist) View.VISIBLE else View.GONE
        binding.serverLayout.hint = if (playlist) "Playlist link (.m3u or .m3u8)" else getString(app.xtrmeplayer.R.string.server)
    }

    private suspend fun checkPlaylist(link: String, userAgent: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val request = okhttp3.Request.Builder().url(link.trim())
            .header("User-Agent", app.xtrmeplayer.data.UserAgent.resolve(this@SetupActivity, userAgent)).build()
        XtreamClient.defaultHttp().newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw java.io.IOException("The playlist server returned HTTP ${response.code}")
            val head = response.body?.source()?.let { it.request(4096); it.buffer.snapshot().utf8() }.orEmpty()
            if (!head.contains("#EXTM3U") && !head.contains("#EXTINF")) throw java.io.IOException("That link is not a playlist (no #EXTM3U found). Check the address.")
        }
    }

    private fun connect() {
        val credentials = Credentials(
            binding.server.text.toString(), if (playlist) "" else binding.username.text.toString(),
            if (playlist) "" else binding.password.text.toString(), binding.userAgent.text.toString(),
            type = if (playlist) Credentials.TYPE_M3U else Credentials.TYPE_XTREAM, epgUrl = binding.epgUrl.text.toString().trim(),
        )
        if (!credentials.configured) {
            binding.status.text = if (playlist) "The playlist link is required" else "Server and username are required"
            return
        }
        binding.connect.isEnabled = false
        binding.progress.visibility = View.VISIBLE
        binding.status.text = getString(app.xtrmeplayer.R.string.connecting)
        lifecycleScope.launch {
            try {
                if (playlist) checkPlaylist(credentials.server, credentials.userAgent) else XtreamClient(credentials).account()
                if (addMode) {
                    // A new provider joins the list and becomes the active one; its channels download in the background.
                    val provider = store.add(binding.providerName.text.toString(), credentials)
                    SyncWorker.schedule(this@SetupActivity)
                    ProviderSwitch.activate(this@SetupActivity, provider.id) // also starts its first download
                    finish()
                    return@launch
                }
                store.save(credentials)
                SyncWorker.schedule(this@SetupActivity)
                SyncWorker.refreshNow(this@SetupActivity)
                openMain()
            } catch (e: Exception) {
                binding.status.text = e.message ?: "Connection failed"
                binding.connect.isEnabled = true
                binding.progress.visibility = View.GONE
            }
        }
    }

    private fun openMain() {
        startActivity(Intent(this, HubActivity::class.java).putExtra(HubActivity.EXTRA_FIRST_START, true))
        finish()
    }

    companion object {
        const val EXTRA_ADD = "add_provider"
        fun addIntent(context: android.content.Context) = Intent(context, SetupActivity::class.java).putExtra(EXTRA_ADD, true)
    }
}
