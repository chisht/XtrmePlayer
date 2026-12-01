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

class SetupActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySetupBinding
    private val store by lazy { CredentialStore(this) }
    private var addMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        addMode = intent.getBooleanExtra(EXTRA_ADD, false)
        if (!addMode && store.load().configured) { openMain(); return }
        binding = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.userAgent.setText(Credentials.DEFAULT_USER_AGENT)
        if (addMode) binding.providerNameLayout.visibility = View.VISIBLE
        binding.connect.setOnClickListener { connect() }
    }

    private fun connect() {
        val credentials = Credentials(
            binding.server.text.toString(), binding.username.text.toString(),
            binding.password.text.toString(), binding.userAgent.text.toString(),
        )
        if (!credentials.configured) {
            binding.status.text = "Server and username are required"
            return
        }
        binding.connect.isEnabled = false
        binding.progress.visibility = View.VISIBLE
        binding.status.text = getString(app.xtrmeplayer.R.string.connecting)
        lifecycleScope.launch {
            try {
                XtreamClient(credentials).account()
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
