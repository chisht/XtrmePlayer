package app.xtrmeplayer.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.ProviderState
import app.xtrmeplayer.data.WatchNext

/** Opens a movie or series from a Continue Watching entry, on the provider it came from. */
class DeepLinkActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val parts = WatchNext.parse(intent?.data)
        val store = CredentialStore(this)
        if (parts == null || store.all().none { it.id == parts[0] }) {
            HubActivity.open(this)
        } else {
            if (ProviderState.activeId(this) != parts[0]) store.setActive(parts[0])
            val (_, kind, id, name) = parts
            HubActivity.open(this) // so Back from the player lands on the main menu
            startActivity(if (kind == "movie") PlayerActivity.mediaIntent(this, id) else SeriesActivity.intent(this, id, name))
        }
        finish()
    }
}
