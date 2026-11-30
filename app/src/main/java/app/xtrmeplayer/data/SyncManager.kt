package app.xtrmeplayer.data

import android.content.Context
import app.xtrmeplayer.net.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SyncManager(context: Context) {
    private val appContext = context.applicationContext
    private val db = PlayerDb.get(appContext)
    private val store = CredentialStore(appContext)

    suspend fun refresh(includeEpg: Boolean = true): CatalogueCounts = withContext(Dispatchers.IO) {
        val credentials = store.load()
        if (!credentials.configured) throw IllegalStateException("Provider account is not configured")
        val client = XtreamClient(credentials)
        client.account()
        val liveCategories = AdultFilter.categories(client.liveCategories())
        val channels = AdultFilter.channels(client.liveStreams(), liveCategories)
        val vodCategories = AdultFilter.categories(runCatching { client.vodCategories() }.getOrDefault(emptyList()))
        val movies = AdultFilter.media(runCatching { client.vodStreams() }.getOrDefault(emptyList()), vodCategories)
        val seriesCategories = AdultFilter.categories(runCatching { client.seriesCategories() }.getOrDefault(emptyList()))
        val series = AdultFilter.media(runCatching { client.series() }.getOrDefault(emptyList()), seriesCategories)
        db.replaceCatalogue(liveCategories, vodCategories, seriesCategories, channels, movies, series)
        if (includeEpg) {
            // A guide problem must never discard a good catalogue; record why instead so the UI can say.
            val status = try {
                client.httpClient.newCall(client.xmlTvRequest()).execute().use { response ->
                    if (!response.isSuccessful) throw IllegalStateException("guide server returned HTTP ${response.code}")
                    val body = response.body ?: throw IllegalStateException("guide server sent nothing")
                    val programmes = XmlTvImporter(db).import(body.byteStream())
                    val matched = db.epgMatchedChannels()
                    "$programmes programmes, $matched of ${channels.size} channels matched"
                }
            } catch (e: Exception) {
                "failed: ${e.message ?: e.javaClass.simpleName}"
            }
            db.putMeta("epg_status", status)
        }
        CatalogueCounts(channels.size, movies.size, series.size)
    }
}
