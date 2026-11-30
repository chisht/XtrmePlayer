package app.xtrmeplayer.data

import android.content.Context
import app.xtrmeplayer.net.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SyncManager(context: Context) {
    private val appContext = context.applicationContext
    private val db = PlayerDb.get(appContext)
    private val store = CredentialStore(appContext)

    /** [progress] is told what the sync is doing, in words the home screen can show. */
    suspend fun refresh(includeEpg: Boolean = true, progress: (String) -> Unit = {}): CatalogueCounts =
        // The periodic and the manual sync are separate jobs; never let two of them write at the same time.
        gate.withLock { withContext(Dispatchers.IO) { run(includeEpg, progress) } }

    private suspend fun run(includeEpg: Boolean, progress: (String) -> Unit): CatalogueCounts {
        val credentials = store.load()
        if (!credentials.configured) throw IllegalStateException("Provider account is not configured")
        val client = XtreamClient(credentials)
        progress("Signing in…")
        client.account()
        progress("Downloading channels…")
        val liveCategories = AdultFilter.categories(client.liveCategories())
        val channels = AdultFilter.channels(client.liveStreams(), liveCategories)
        progress("Downloading movies and series…")
        val vodCategories = AdultFilter.categories(runCatching { client.vodCategories() }.getOrDefault(emptyList()))
        val movies = AdultFilter.media(runCatching { client.vodStreams() }.getOrDefault(emptyList()), vodCategories)
        val seriesCategories = AdultFilter.categories(runCatching { client.seriesCategories() }.getOrDefault(emptyList()))
        val series = AdultFilter.media(runCatching { client.series() }.getOrDefault(emptyList()), seriesCategories)
        progress("Saving ${channels.size} channels, ${movies.size} movies, ${series.size} series…")
        db.replaceCatalogue(liveCategories, vodCategories, seriesCategories, channels, movies, series)
        if (includeEpg) {
            progress("Downloading the TV guide…")
            // A guide problem must never discard a good catalogue; record why instead so the UI can say.
            val status = try {
                client.httpClient.newCall(client.xmlTvRequest()).execute().use { response ->
                    if (!response.isSuccessful) throw IllegalStateException("guide server returned HTTP ${response.code}")
                    val body = response.body ?: throw IllegalStateException("guide server sent nothing")
                    val programmes = XmlTvImporter(db).import(body.byteStream()) { n -> progress("Importing the TV guide… $n programmes") }
                    progress("Matching the guide to your channels…")
                    val matched = db.epgMatchedChannels()
                    "$programmes programmes, $matched of ${channels.size} channels matched"
                }
            } catch (e: Exception) {
                CrashLog.note(appContext, "Guide update failed", e)
                "failed: ${e.message ?: e.javaClass.simpleName}"
            }
            db.putMeta("epg_status", status)
        }
        db.putMeta("sync_error", "")
        return CatalogueCounts(channels.size, movies.size, series.size)
    }

    private companion object {
        val gate = Mutex()
    }
}
