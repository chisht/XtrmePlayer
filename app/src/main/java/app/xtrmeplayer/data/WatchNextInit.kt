package app.xtrmeplayer.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Sent by Android TV after install/boot so the app can publish its home-screen channel and show up in Customize channels. */
class WatchNextInit : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try { WatchNext.ensureChannel(context) } catch (e: Exception) { CrashLog.note(context, "Home screen channel could not be created", e) }
    }
}
