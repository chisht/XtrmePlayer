package app.xtrmeplayer

import android.app.Application
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.work.SyncWorker

class XtrmeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SyncWorker.createChannel(this)
        if (CredentialStore(this).load().configured) SyncWorker.schedule(this)
    }
}
