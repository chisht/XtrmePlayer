package app.xtrmeplayer.ui

import android.content.Intent
import app.xtrmeplayer.data.syncWatched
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

class SettingsActivity : ThemedActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private val store by lazy { CredentialStore(this) }

    private val exportFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) try {
            contentResolver.openOutputStream(uri)?.use { it.write(app.xtrmeplayer.data.Backup.export(this).toByteArray()) }
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) { Toast.makeText(this, "Could not save: ${e.message}", Toast.LENGTH_LONG).show() }
    }
    private val importFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) try {
            val text = contentResolver.openInputStream(uri)?.use { String(it.readBytes()) } ?: ""
            val message = app.xtrmeplayer.data.Backup.restore(this, text)
            androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Restore").setMessage("$message\n\nThe app restarts to apply it.")
                .setPositiveButton("OK") { _, _ -> startActivity(Intent(this, HubActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }.show()
        } catch (e: Exception) { Toast.makeText(this, "Could not read it: ${e.message}", Toast.LENGTH_LONG).show() }
    }

    /** No file picker on some TVs: the backup then goes to the Downloads folder instead. */
    private fun exportToDownloads() {
        if (android.os.Build.VERSION.SDK_INT < 29) { Toast.makeText(this, "This TV has no file picker, so the backup cannot be saved", Toast.LENGTH_LONG).show(); return }
        try {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "xtrmeplayer-backup.json")
                put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/json")
            }
            val uri = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IllegalStateException("no Downloads folder")
            contentResolver.openOutputStream(uri)?.use { it.write(app.xtrmeplayer.data.Backup.export(this).toByteArray()) }
            Toast.makeText(this, "Saved to Downloads/xtrmeplayer-backup.json", Toast.LENGTH_LONG).show()
        } catch (e: Exception) { Toast.makeText(this, "Could not save: ${e.message}", Toast.LENGTH_LONG).show() }
    }

    // Channel up/down (the Page up/down keys) scroll the long page a screen at a time.
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            val key = app.xtrmeplayer.data.KeyMapStore.get(this).resolve(app.xtrmeplayer.data.KeyContext.BROWSE, event.keyCode)
            if (key == app.xtrmeplayer.data.KeyAction.PAGE_UP || key == app.xtrmeplayer.data.KeyAction.PAGE_DOWN) {
                (binding.root as? android.widget.ScrollView)?.pageScroll(if (key == app.xtrmeplayer.data.KeyAction.PAGE_UP) android.view.View.FOCUS_UP else android.view.View.FOCUS_DOWN)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        showHidden(AppPrefs(this))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val credentials = store.load()
        binding.server.setText(credentials.server); binding.username.setText(credentials.username)
        binding.password.setText(credentials.password); binding.userAgent.setText(credentials.userAgent)
        if (credentials.isPlaylist) {
            // A playlist has no login: its link takes the server's place, and the guide link is the one extra.
            binding.usernameLayout.visibility = android.view.View.GONE
            binding.passwordLayout.visibility = android.view.View.GONE
            binding.serverLayout.hint = "Playlist link (.m3u or .m3u8)"
            binding.epgLayout.visibility = android.view.View.VISIBLE
            binding.epgUrl.setText(credentials.epgUrl)
            binding.accountCheck.visibility = android.view.View.GONE
            binding.accountInfo.visibility = android.view.View.GONE
            binding.connTest.visibility = android.view.View.GONE
            binding.adaptSwitch.visibility = android.view.View.GONE
        }
        val prefs = AppPrefs(this)
        binding.hideAdult.isChecked = prefs.hideAdult
        fun listenHideAdult() {
            binding.hideAdult.setOnCheckedChangeListener { _, checked ->
                fun set(value: Boolean) {
                    binding.hideAdult.setOnCheckedChangeListener(null)
                    binding.hideAdult.isChecked = value
                    prefs.hideAdult = value
                    listenHideAdult()
                }
                if (checked) {
                    prefs.hideAdult = true
                    Thread { app.xtrmeplayer.data.WatchNext.purgeAdult(applicationContext) }.start()
                } else { set(true); requirePin { set(false) } } // stays on until the PIN is right
            }
        }
        listenHideAdult()
        fun showPin() { binding.pinButton.text = "Parental PIN: " + if (app.xtrmeplayer.data.ParentalPin(this).isSet) "on (asked before showing adult or hidden groups)" else "off" }
        showPin()
        binding.pinButton.scaleOnFocus(1.05f)
        binding.pinButton.setOnClickListener { managePin { showPin() } }
        val formats = listOf("auto" to "Automatic (MPEG-TS, HLS when a channel fails)", "ts" to "Always MPEG-TS", "hls" to "Always HLS")
        fun showFormat() { binding.liveFormatButton.text = "Live channel format: " + formats.first { it.first == prefs.liveFormat }.second.substringBefore(" (") }
        showFormat()
        binding.liveFormatButton.scaleOnFocus(1.05f)
        binding.liveFormatButton.visibility = if (credentials.isPlaylist) View.GONE else View.VISIBLE
        binding.liveFormatButton.setOnClickListener {
            choose("Live channel format", formats.map { it.second }, formats.indexOfFirst { it.first == prefs.liveFormat }) { prefs.liveFormat = formats[it].first; showFormat() }
        }
        binding.autoplaySwitch.isChecked = prefs.autoplayNext
        binding.autoplaySwitch.setOnCheckedChangeListener { _, checked -> prefs.autoplayNext = checked }
        binding.pipSwitch.visibility = if (hasTouch) View.VISIBLE else View.GONE
        binding.pipSwitch.isChecked = prefs.pictureInPicture
        binding.pipSwitch.setOnCheckedChangeListener { _, checked -> prefs.pictureInPicture = checked }
        fun showTmdb() { binding.tmdbButton.text = "TMDB API key: " + if (prefs.tmdbKey.isBlank()) "not set" else "set" }
        showTmdb()
        binding.tmdbButton.scaleOnFocus(1.05f)
        binding.tmdbButton.setOnClickListener {
            val field = android.widget.EditText(this).apply { isSingleLine = true; hint = "API key or read access token"; setText(prefs.tmdbKey) }
            androidx.appcompat.app.AlertDialog.Builder(this).setTitle("TMDB API key").setView(field)
                .setPositiveButton("Save") { _, _ -> prefs.tmdbKey = field.text.toString(); showTmdb() }
                .setNeutralButton("Remove") { _, _ -> prefs.tmdbKey = ""; showTmdb() }
                .setNegativeButton("Cancel", null).show()
        }
        binding.appUpdate.scaleOnFocus(1.05f)
        binding.appUpdate.setOnClickListener { checkForUpdate() }
        binding.previewSwitch.isChecked = prefs.previewOnFocus
        binding.previewSwitch.setOnCheckedChangeListener { _, checked -> prefs.previewOnFocus = checked; showPreviewDelay(prefs) }
        binding.smoothSwitch.isChecked = prefs.smoothTransition
        binding.smoothSwitch.setOnCheckedChangeListener { _, checked -> prefs.smoothTransition = checked }
        val sizes = listOf(0.85f to "Small", 1.0f to "Normal", 1.15f to "Large", 1.3f to "Extra large")
        fun sizeLabel() = "Text size: " + (sizes.firstOrNull { it.first == prefs.textScale }?.second ?: "Normal")
        binding.textSizeButton.scaleOnFocus(1.05f)
        binding.textSizeButton.text = sizeLabel()
        binding.textSizeButton.setOnClickListener {
            choose("Text size (smaller fits long channel names)", sizes.map { it.second }, sizes.indexOfFirst { it.first == prefs.textScale }) {
                prefs.textScale = sizes[it].first
                // Every open screen still has the old size: start again from the main menu.
                startActivity(Intent(this, HubActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
        }
        binding.skinButton.scaleOnFocus(1.05f)
        binding.skinButton.text = "Colour skin: " + Skins.of(prefs.skin).label
        binding.skinButton.setOnClickListener {
            val skins = Skins.all
            choose("Colour skin", skins.map { it.label }, skins.indexOfFirst { it.key == prefs.skin }) {
                prefs.skin = skins[it].key
                // Every open screen still wears the old colours: start again from the main menu.
                startActivity(Intent(this, HubActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
        }
        binding.backupExport.scaleOnFocus(1.05f)
        binding.backupExport.setOnClickListener { try { exportFile.launch("xtrmeplayer-backup.json") } catch (_: Exception) { exportToDownloads() } }
        binding.backupImport.scaleOnFocus(1.05f)
        binding.backupImport.setOnClickListener {
            // A backup can hold "show adult groups", so it needs the PIN too.
            requirePin { try { importFile.launch(arrayOf("application/json", "text/plain", "*/*")) }
            catch (_: Exception) { Toast.makeText(this, "This TV has no file picker, so a backup cannot be chosen here", Toast.LENGTH_LONG).show() } }
        }
        binding.pictureButton.scaleOnFocus(1.05f)
        val pictures = listOf("fit" to "Fit (all of the picture)", "zoom" to "Zoom (fill the screen, crop the edges)", "stretch" to "Stretch (fill, distort)")
        fun showPicture() { binding.pictureButton.text = "Full-screen picture size: " + pictures.first { it.first == prefs.pictureMode }.second.substringBefore(" (") }
        binding.pictureButton.setOnClickListener {
            choose("Full-screen picture size", pictures.map { it.second }, pictures.indexOfFirst { it.first == prefs.pictureMode }) { prefs.pictureMode = pictures[it].first; showPicture() }
        }
        showPicture()
        binding.frameRateSwitch.isChecked = prefs.matchFrameRate
        binding.frameRateSwitch.setOnCheckedChangeListener { _, checked -> prefs.matchFrameRate = checked }
        binding.bufferButton.scaleOnFocus(1.05f)
        binding.bufferButton.setOnClickListener {
            val modes = app.xtrmeplayer.data.BufferMode.values().toList()
            choose("Movie and series buffering", modes.map { it.label }, modes.indexOf(prefs.vodBuffer)) { prefs.vodBuffer = modes[it]; showBuffer(prefs) }
        }
        showBuffer(prefs)
        binding.keysButton.scaleOnFocus(1.05f)
        binding.keysButton.setOnClickListener { startActivity(Intent(this, KeysActivity::class.java)) }
        binding.previewDelay.scaleOnFocus(1.05f)
        binding.previewDelay.setOnClickListener {
            val steps = listOf(1, 2, 3, 5, 8, 10)
            choose("Wait before playing the highlighted channel", steps.map { "$it seconds" }, steps.indexOf(prefs.previewDelaySeconds)) {
                prefs.previewDelaySeconds = steps[it]; showPreviewDelay(prefs)
            }
        }
        showPreviewDelay(prefs)
        binding.resumeSwitch.isChecked = prefs.resumeLast
        binding.resumeSwitch.setOnCheckedChangeListener { _, checked -> prefs.resumeLast = checked }
        binding.save.setOnClickListener {
            saveTraktFields()
            val before = store.load()
            val after = before.copy(server = binding.server.text.toString(), username = binding.username.text.toString(), password = binding.password.text.toString(), userAgent = binding.userAgent.text.toString(), epgUrl = if (before.isPlaylist) binding.epgUrl.text.toString().trim() else before.epgUrl)
            store.save(after)
            if (before.server.trim() != after.server.trim()) prefs.serverTimezone = "" // asked for again; catch-up times depend on it
            // A running update is only restarted when the login changed; otherwise pressing this must not throw away minutes of downloading.
            val loginChanged = before.server != after.server || before.username != after.username || before.password != after.password || before.userAgent != after.userAgent
            SyncWorker.schedule(this); SyncWorker.refreshNow(this, replace = loginChanged)
            Toast.makeText(this, "Saved. Refresh queued.", Toast.LENGTH_SHORT).show(); finish()
        }
        binding.providers.setOnClickListener { startActivity(Intent(this, ProvidersActivity::class.java)) }
        binding.signOut.setOnClickListener {
            // Signs out of the provider in use; with others saved, the app carries on with the first of them.
            val current = store.active()
            val rest = if (current != null) store.remove(current.id) else emptyList()
            if (rest.isNotEmpty()) app.xtrmeplayer.data.ProviderSwitch.activate(this, rest.first().id)
            else startActivity(Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        binding.watchNextTest.scaleOnFocus(1.05f)
        binding.watchNextTest.setOnClickListener {
            val result = app.xtrmeplayer.data.WatchNext.selfTest(this)
            androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Continue Watching test").setMessage(result).setPositiveButton("OK", null).show()
        }
        binding.watchNextSwitch.isChecked = prefs.watchNext
        binding.watchNextSwitch.setOnCheckedChangeListener { _, checked -> prefs.watchNext = checked }
        binding.homeRowsSwitch.isChecked = prefs.homeRows
        binding.homeRowsSwitch.setOnCheckedChangeListener { _, checked -> prefs.homeRows = checked; app.xtrmeplayer.data.HomeRows.refreshAsync(this, force = true) }
        binding.askProvider.isChecked = prefs.askProviderAtStart
        binding.askProvider.setOnCheckedChangeListener { _, checked -> prefs.askProviderAtStart = checked }
        showStartIn(prefs)
        binding.startIn.scaleOnFocus(1.05f)
        binding.startIn.setOnClickListener {
            val keys = listOf("menu", "live", "last")
            choose("Open the app on", listOf("The main menu", "Live TV", "The last section used"), keys.indexOf(prefs.startIn)) {
                prefs.startIn = keys[it]; showStartIn(prefs)
            }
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
                else "Channels updated ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(last))}  ·  Guide: ${db.meta("epg_status").ifBlank { "not downloaded yet" }}" +
                    db.meta("sync_warnings").let { if (it.isNotBlank()) "  ·  Could not load $it" else "" }
            }
        }
        showHidden(prefs)
        binding.refreshNow.scaleOnFocus(1.05f)
        binding.refreshNow.setOnClickListener {
            // The same background update as the automatic one, so only one ever runs at a time.
            SyncWorker.refreshNow(this, replace = false)
            Toast.makeText(this, "Update started. Its progress shows at the top of the home screen.", Toast.LENGTH_LONG).show()
        }
        binding.accountCheck.setOnClickListener { checkAccount() }
        setupTrakt()
        if (credentials.configured) checkAccount()
        binding.unhide.scaleOnFocus(1.05f)
        binding.unhide.setOnClickListener { requirePin { startActivity(Intent(this, ManageGroupsActivity::class.java)) } }
        binding.revealHidden.scaleOnFocus(1.05f)
        binding.revealHidden.setOnClickListener { requirePin { chooseReveal(this, prefs) { showHidden(prefs) } } }
        binding.advancedToggle.setOnClickListener {
            val open = binding.advancedBox.visibility != View.VISIBLE
            binding.advancedBox.visibility = if (open) View.VISIBLE else View.GONE
            binding.advancedToggle.text = if (open) "Advanced \u25BE" else "Advanced \u25B8"
        }
        binding.clearReport.setOnClickListener { CrashLog.clear(this); showReport() }
        binding.close.setOnClickListener { finish() }
    }

    private fun checkForUpdate() {
        binding.appUpdate.isEnabled = false
        binding.appUpdate.text = "Checking…"
        fun done(message: String?) {
            binding.appUpdate.isEnabled = true
            binding.appUpdate.text = "Check for a new version of the app"
            if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
        lifecycleScope.launch {
            val release = try { withContext(Dispatchers.IO) { app.xtrmeplayer.data.AppUpdate.latest(XtreamClient.defaultHttp()) } }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { done("Could not check: ${e.message}"); return@launch }
            done(null)
            if (release.code <= app.xtrmeplayer.data.AppUpdate.installedCode(this@SettingsActivity)) { done("You have the newest version"); return@launch }
            androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity).setTitle("Version ${release.name} is available")
                .setMessage("Your settings and login stay as they are.")
                .setPositiveButton("Download and install") { _, _ -> installUpdate(release) }.setNegativeButton("Not now", null).show()
        }
    }

    private fun installUpdate(release: app.xtrmeplayer.data.Release) {
        if (!packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "Allow XtrmePlayer to install apps, then check again", Toast.LENGTH_LONG).show()
            try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName"))) }
            catch (_: Exception) { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
            return
        }
        binding.appUpdate.isEnabled = false
        lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    app.xtrmeplayer.data.AppUpdate.download(this@SettingsActivity, XtreamClient.defaultHttp(), release) { percent -> runOnUiThread { binding.appUpdate.text = "Downloading… $percent%" } }
                }
                startActivity(app.xtrmeplayer.data.AppUpdate.installIntent(this@SettingsActivity, file))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { Toast.makeText(this@SettingsActivity, "Could not update: ${e.message}", Toast.LENGTH_LONG).show() }
            binding.appUpdate.isEnabled = true
            binding.appUpdate.text = "Check for a new version of the app"
        }
    }

    /** Opens one stream for about a minute and watches whether the provider's connection count moves. */
    private fun runConnectionTest() {
        val saved = store.load()
        if (!saved.configured) return
        if (saved.isPlaylist) { binding.connResult.visibility = View.VISIBLE; binding.connResult.text = "A playlist does not report connection counts, so there is nothing to test."; return }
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

    // ------------------------------------------------------------------ Trakt

    private val traktStore by lazy { app.xtrmeplayer.data.TraktStore(this) }
    private val traktClient by lazy { app.xtrmeplayer.data.TraktClient(traktStore) }

    private fun setupTrakt() {
        val account = traktStore.load()
        binding.traktClientId.setText(account.clientId); binding.traktSecret.setText(account.clientSecret)
        binding.traktLink.setOnClickListener { linkTrakt() }
        binding.traktSync.setOnClickListener { syncTrakt() }
        binding.traktUnlink.setOnClickListener {
            lifecycleScope.launch {
                try { traktClient.unlink() } catch (_: Exception) { }
                app.xtrmeplayer.data.TraktCache(this@SettingsActivity).clear()
                showTrakt()
            }
        }
        showTrakt()
    }

    private fun saveTraktFields() {
        traktStore.save(traktStore.load().copy(clientId = binding.traktClientId.text.toString().trim(), clientSecret = binding.traktSecret.text.toString().trim()))
    }

    private fun showTrakt(message: String? = null) {
        val account = traktStore.load()
        binding.traktStatus.text = message ?: when {
            account.linked -> "Linked${if (account.username.isNotBlank()) " as ${account.username}" else ""}. What you watch is sent to Trakt."
            account.configured -> "Not linked yet. Press Link Trakt account."
            else -> "Not set up."
        }
        binding.traktLink.isEnabled = !account.linked
        binding.traktSync.isEnabled = account.linked
        binding.traktUnlink.isEnabled = account.linked
    }

    /** Shows a short code to type at trakt.tv/activate, then waits for Trakt to confirm it. */
    private fun linkTrakt() {
        saveTraktFields()
        if (!traktStore.load().configured) { showTrakt("Enter the Client ID and Secret first."); return }
        lifecycleScope.launch {
            val code = try { traktClient.deviceCode() } catch (e: Exception) { showTrakt(e.message); return@launch }
            if (code == null) { showTrakt("Trakt did not accept the Client ID. Check it and try again."); return@launch }
            val dialog = androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Link Trakt")
                .setMessage("On your phone or computer go to\n${code.url}\nand enter this code:\n\n${code.userCode}")
                .setNegativeButton("Cancel", null).show()
            var interval = code.interval
            val end = System.currentTimeMillis() + code.expiresIn * 1000L
            var failure: String? = null
            var linked = false
            while (dialog.isShowing && System.currentTimeMillis() < end) {
                kotlinx.coroutines.delay(interval * 1000L)
                if (!dialog.isShowing) break
                val poll = try { traktClient.pollToken(code) } catch (e: Exception) { failure = e.message; break }
                if (poll is app.xtrmeplayer.data.TraktPoll.Linked) { linked = true; break }
                if (poll is app.xtrmeplayer.data.TraktPoll.SlowDown) interval++
                if (poll is app.xtrmeplayer.data.TraktPoll.Failed) { failure = poll.message; break }
            }
            dialog.dismiss()
            showTrakt(failure)
            if (linked) syncTrakt()
        }
    }

    private fun syncTrakt() {
        binding.traktSync.isEnabled = false
        showTrakt("Downloading your watched list…")
        lifecycleScope.launch {
            val message = try {
                val (movies, shows) = withContext(Dispatchers.IO) { traktClient.syncWatched(app.xtrmeplayer.data.TraktCache(this@SettingsActivity)) }
                "Synced: $movies movies and $shows shows watched on Trakt."
            } catch (e: Exception) { e.message }
            showTrakt(message)
        }
    }

    /** Asks the provider for the subscription's status, end date and connections. */
    private fun checkAccount() {
        val saved = store.load()
        if (!saved.configured) { binding.accountInfo.text = "Sign in first."; return }
        if (saved.isPlaylist) { binding.accountInfo.text = "A playlist has no account details (expiry, connections)."; return }
        binding.accountCheck.isEnabled = false
        binding.accountInfo.text = "Checking…"
        lifecycleScope.launch {
            val text = try {
                val account = withContext(Dispatchers.IO) { app.xtrmeplayer.net.XtreamClient(saved).account() }
                app.xtrmeplayer.data.AccountInfo.from(account)?.describe(System.currentTimeMillis()) {
                    java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it))
                } ?: "The provider did not report subscription details."
            } catch (e: Exception) { "Could not check: ${e.message}" }
            binding.accountInfo.text = text
            binding.accountCheck.isEnabled = true
        }
    }

    /** A list to choose from (the current choice ticked), instead of a button that steps through values when pressed. */
    private fun choose(title: String, labels: List<String>, current: Int, pick: (Int) -> Unit) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, which -> pick(which); dialog.dismiss() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showBuffer(prefs: AppPrefs) {
        binding.bufferButton.text = "Movie and series buffering: ${prefs.vodBuffer.label}"
    }

    private fun showPreviewDelay(prefs: AppPrefs) {
        // Always selectable (a greyed-out button cannot be reached with the remote); the label says when previewing is off.
        binding.previewDelay.text = "Wait before playing: ${prefs.previewDelaySeconds} s" +
            if (prefs.previewOnFocus) "" else "  \u00B7  preview is off, turn it on above"
    }

    private fun showHidden(prefs: AppPrefs) {
        val count = prefs.hiddenChannels.size + prefs.storedHiddenGroups.size
        binding.unhide.text = if (count == 0) "Manage groups (hide or show several at once)" else "Manage groups ($count hidden)"
        binding.revealHidden.text = "Hidden groups: " + revealLabel(prefs)
    }

    private fun showStartIn(prefs: AppPrefs) {
        binding.startIn.text = "Open the app on: " + when (prefs.startIn) { "live" -> "Live TV"; "last" -> "the last section used"; else -> "the main menu" }
    }

    private fun showReport() {
        binding.problemReport.text = CrashLog.read(this).ifBlank { "Nothing recorded. If the app crashes or an update fails, the details are saved here." }
    }
}
