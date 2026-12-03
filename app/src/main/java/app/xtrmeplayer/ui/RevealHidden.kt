package app.xtrmeplayer.ui

import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import app.xtrmeplayer.data.AppPrefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the "show hidden groups" switch is doing now, for a button label. Adult groups are never part of it. */
fun revealLabel(prefs: AppPrefs): String = when {
    !prefs.revealingHidden -> "hidden"
    prefs.revealHiddenUntil == Long.MAX_VALUE -> "showing (until switched off)"
    else -> "showing until " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(prefs.revealHiddenUntil))
}

/** Show the groups that were hidden again: not at all, for an hour, for the day, or until switched off. */
fun chooseReveal(activity: AppCompatActivity, prefs: AppPrefs, done: () -> Unit) {
    val hour = 3_600_000L
    val labels = arrayOf("Off: hidden groups stay hidden", "Show them for 1 hour", "Show them for 8 hours", "Show them until I switch it off")
    AlertDialog.Builder(activity).setTitle("Hidden groups (adult groups stay hidden)")
        .setSingleChoiceItems(labels, if (!prefs.revealingHidden) 0 else if (prefs.revealHiddenUntil == Long.MAX_VALUE) 3 else 1) { dialog, which ->
            prefs.revealHiddenUntil = when (which) {
                1 -> System.currentTimeMillis() + hour
                2 -> System.currentTimeMillis() + 8 * hour
                3 -> Long.MAX_VALUE
                else -> 0L
            }
            dialog.dismiss(); done()
        }
        .setNegativeButton("Cancel", null).show()
}
