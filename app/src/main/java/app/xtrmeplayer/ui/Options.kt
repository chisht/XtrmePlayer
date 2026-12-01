package app.xtrmeplayer.ui

import android.content.Context
import android.view.View
import androidx.appcompat.app.AlertDialog

/** One entry in a context menu. */
class Option(val label: String, val action: () -> Unit)

/** The context menu opened by holding OK or pressing Menu. Back closes it; focus starts on the first entry. */
fun showOptions(context: Context, title: String, options: List<Option>) {
    if (options.isEmpty()) return
    AlertDialog.Builder(context)
        .setTitle(title)
        .setItems(options.map { it.label }.toTypedArray()) { _, which -> options[which].action() }
        .show()
}

/** Hold OK on this view to open its context menu. The Options key (Menu, blue, or whatever is set in Remote keys) does the same. */
fun View.onOptions(open: () -> Unit) {
    setOnLongClickListener { open(); true }
}

/** Programme menu: look the title up in the guide (other airings) or among movies and series. */
fun programmeOptions(context: Context, title: String, extra: List<Option> = emptyList()) = showOptions(context, title, extra + listOf(
    Option("Search this title in the guide") { context.startActivity(SearchActivity.intent(context, title, guide = true)) },
    Option("Search movies and series") { context.startActivity(SearchActivity.intent(context, title)) },
))

/** Opens [intent] with the picture growing out of [from] (the small window) when the setting allows, else plainly. */
fun androidx.appcompat.app.AppCompatActivity.startGrowing(intent: android.content.Intent, from: View) {
    if (app.xtrmeplayer.data.AppPrefs(this).smoothTransition) {
        startActivity(intent, android.app.ActivityOptions.makeSceneTransitionAnimation(this, from, "stream").toBundle())
    } else startActivity(intent)
}
