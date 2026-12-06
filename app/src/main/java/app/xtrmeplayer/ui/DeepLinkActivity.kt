package app.xtrmeplayer.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import app.xtrmeplayer.data.CredentialStore
import app.xtrmeplayer.data.ProviderState
import app.xtrmeplayer.data.WatchNext

/** Opens a movie or series from a Continue Watching entry, on the provider it came from. */
class DeepLinkActivity : ThemedActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val parts = WatchNext.parse(intent?.data)
        val store = CredentialStore(this)
        if (parts == null || store.all().none { it.id == parts[0] }) {
            HubActivity.open(this)
        } else {
            if (ProviderState.activeId(this) != parts[0]) store.setActive(parts[0])
            val (_, kind, id, name, seriesId) = parts
            HubActivity.open(this) // so Back from the player lands on the main menu
            val episode = if (kind == "episode") app.xtrmeplayer.data.PlayerDb.get(this).episodes(seriesId).firstOrNull { it.id == id } else null
            startActivity(when {
                kind == "channel" -> PlayerActivity.channelIntent(this, id, "*", false)
                kind == "movie" -> PlayerActivity.mediaIntent(this, id)
                episode != null -> PlayerActivity.episodeIntent(
                    this, app.xtrmeplayer.net.XtreamClient(store.load()).episodeUrl(episode.id, episode.extension),
                    "S${episode.season} E${episode.number}  ${episode.title}", "episode:${episode.id}", seriesId, name, episode.season, episode.number,
                )
                else -> SeriesActivity.intent(this, if (kind == "series") id else seriesId.ifBlank { id }, name)
            })
        }
        finish()
    }
}
