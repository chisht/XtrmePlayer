package app.xtrmeplayer.data

import android.content.Context
import app.xtrmeplayer.net.XtreamClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** [catalogueReady]: the channel lists are saved and can be browsed while the rest (the guide) carries on. */
data class SyncProgress(val text: String, val catalogueReady: Boolean = false)

class SyncManager(context: Context) {
    private val appContext = context.applicationContext
    private val db = PlayerDb.get(appContext)
    private val store = CredentialStore(appContext)

    /** [progress] is told what the sync is doing, in words the home screen can show. */
    suspend fun refresh(includeEpg: Boolean = true, progress: (SyncProgress) -> Unit = {}): CatalogueCounts =
        // The periodic and the manual sync are separate jobs; never let two of them write at the same time.
        gate.withLock {
            withContext(Dispatchers.IO) {
                // The update is heavy; on a slow TV box it must not take the CPU away from the screen. The pool thread is
                // reused, so its priority is put back afterwards.
                val tid = android.os.Process.myTid()
                val before = android.os.Process.getThreadPriority(tid)
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                try { run(includeEpg, progress) } finally { android.os.Process.setThreadPriority(tid, before) }
            }
        }

    private suspend fun run(includeEpg: Boolean, report: (SyncProgress) -> Unit): CatalogueCounts {
        val credentials = store.load()
        if (!credentials.configured) throw IllegalStateException("Provider account is not configured")
        val client = XtreamClient(credentials)
        fun progress(text: String, ready: Boolean = false) = report(SyncProgress(text, ready))
        progress("Signing in…")
        client.account()
        progress("Downloading channels…")
        val liveCategories = AdultFilter.categories(client.liveCategories())
        val channels = AdultFilter.channels(client.liveStreams(), liveCategories)
        // Movies and series are optional (a live-only account has none), but a failure must be said, not hidden:
        // a quiet empty list looked exactly like "this provider has no movies".
        val warnings = mutableListOf<String>()
        suspend fun <T> optional(what: String, load: suspend () -> List<T>): List<T> = try {
            load()
        } catch (e: Throwable) {
            val reason = e.message ?: e.javaClass.simpleName
            CrashLog.note(appContext, "Could not load $what", e)
            warnings += "$what: $reason"
            emptyList()
        }
        progress("Downloading movie groups…")
        val vodCategories = AdultFilter.categories(optional("movie groups") { client.vodCategories() })
        progress("Downloading movies…")
        val movies = AdultFilter.media(optional("movies") { client.vodStreams() }, vodCategories)
        progress("Downloading series…")
        val seriesCategories = AdultFilter.categories(optional("series groups") { client.seriesCategories() })
        val series = AdultFilter.media(optional("series") { client.series() }, seriesCategories)
        progress("Saving ${channels.size} channels, ${movies.size} movies, ${series.size} series…")
        db.replaceCatalogue(liveCategories, vodCategories, seriesCategories, channels, movies, series)
        if (includeEpg) {
            progress("Channels are ready. Downloading the TV guide, you can watch meanwhile…", true)
            // A guide problem must never discard a good catalogue; record why instead so the UI can say.
            fun download(http: okhttp3.OkHttpClient): String =
                http.newCall(client.xmlTvRequest()).execute().use { response ->
                    if (!response.isSuccessful) throw IllegalStateException("guide server returned HTTP ${response.code}")
                    val body = response.body ?: throw IllegalStateException("guide server sent nothing")
                    val programmes = XmlTvImporter(db).import(
                        body.byteStream(),
                        onProgress = { n -> progress("Channels are ready. Importing the TV guide, $n programmes so far. You can watch meanwhile.", true) },
                        wantedIds = channels.map { it.epgId }.filter { it.isNotBlank() }.toSet(),
                        wantedNames = channels.map { epgName(it.name) }.filter { it.isNotEmpty() }.toSet(),
                    )
                    progress("Matching the guide to your channels…", true)
                    val matched = db.epgMatchedChannels()
                    "$programmes programmes, $matched of ${channels.size} channels matched"
                }
            // Seen on a real provider: the big guide file died part-way with "stream was reset: PROTOCOL_ERROR" (HTTP/2).
            // Try again, then fall back to plain HTTP/1.1, which that server handles.
            val http1 = client.httpClient.newBuilder().protocols(listOf(okhttp3.Protocol.HTTP_1_1)).build()
            var status = ""
            val prefs = AppPrefs(appContext)
            // Start with whichever worked last time, so a provider that needs HTTP/1.1 is not tried over HTTP/2 first.
            val http1Attempts = GuideAttempts.http1Flags(prefs.guideHttp1)
            for (attempt in 1..3) {
                val useHttp1 = http1Attempts[attempt - 1]
                try {
                    status = download(if (useHttp1) http1 else client.httpClient)
                    if (prefs.guideHttp1 != useHttp1) prefs.guideHttp1 = useHttp1
                    if (attempt > 1) CrashLog.note(appContext, "Guide downloaded on attempt $attempt over ${if (useHttp1) "HTTP/1.1" else "HTTP/2"}: $status")
                    break
                } catch (e: Exception) {
                    val over = if (useHttp1) "HTTP/1.1" else "HTTP/2"
                    // A failed attempt that is retried is one line; the full trace is kept only when the last attempt fails too.
                    if (attempt < 3) CrashLog.note(appContext, "Guide download attempt $attempt of 3 over $over failed: ${e.message ?: e.javaClass.simpleName}")
                    else CrashLog.note(appContext, "Guide update failed (attempt $attempt of 3 over $over)", e)
                    status = "failed: ${e.message ?: e.javaClass.simpleName}"
                    if (attempt < 3) progress("The guide download was interrupted, trying again…", true)
                }
            }
            db.putMeta("epg_status", status)
        }
        db.putMeta("sync_error", "")
        db.putMeta("sync_warnings", warnings.joinToString("; "))
        return CatalogueCounts(channels.size, movies.size, series.size)
    }

    private companion object {
        val gate = Mutex()
    }
}
