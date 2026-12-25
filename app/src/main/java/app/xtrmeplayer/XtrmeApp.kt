package app.xtrmeplayer

import android.app.Application
import app.xtrmeplayer.data.CrashLog
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.work.SyncWorker

class XtrmeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        SyncWorker.createChannel(this)
        if (CredentialStore(this).load().configured) SyncWorker.schedule(this)
        // Publish the home-screen channel once so the app is listed under Customize channels.
        Thread { app.xtrmeplayer.net.PausableLiveSource.clean(cacheDir); try { app.xtrmeplayer.data.WatchNext.ensureChannel(this) } catch (_: Exception) {} }.start()
    }
}
