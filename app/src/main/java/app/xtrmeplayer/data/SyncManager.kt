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
        val liveCategories = client.liveCategories()
        val channels = client.liveStreams()
        val vodCategories = runCatching { client.vodCategories() }.getOrDefault(emptyList())
        val movies = runCatching { client.vodStreams() }.getOrDefault(emptyList())
        val seriesCategories = runCatching { client.seriesCategories() }.getOrDefault(emptyList())
        val series = runCatching { client.series() }.getOrDefault(emptyList())
        db.replaceCatalogue(liveCategories, vodCategories, seriesCategories, channels, movies, series)
        if (includeEpg) {
            client.httpClient.newCall(client.xmlTvRequest()).execute().use { response ->
                if (!response.isSuccessful) throw IllegalStateException("EPG server returned HTTP ${response.code}")
                val body = response.body ?: throw IllegalStateException("Server returned an empty EPG")
                XmlTvImporter(db).import(body.byteStream())
            }
        }
        CatalogueCounts(channels.size, movies.size, series.size)
    }
}
