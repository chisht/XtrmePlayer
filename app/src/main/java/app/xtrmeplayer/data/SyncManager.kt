package app.xtrmeplayer.data

import android.content.Context
import app.xtrmeplayer.net.XtreamClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** [catalogueReady]: the channel lists are saved and can be browsed while the rest (the guide) carries on. */
data class SyncProgress(val text: String, val catalogueReady: Boolean = false)

class SyncManager(context: Context) {
    private val appContext = context.applicationContext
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
        // The login and the database are taken together, here: this may have waited for another update to finish, and the
        // provider can have been switched meanwhile. One provider's channels must never land in the other's database.
        val provider = store.active()
        val credentials = provider?.credentials ?: Credentials()
        if (provider == null || !credentials.configured) throw IllegalStateException("Provider account is not configured")
        val db = PlayerDb.get(appContext, provider.dbFile)
        val context = currentCoroutineContext()
        // Reporting is also where a cancelled update stops: the guide import runs for minutes without suspending.
        fun progress(text: String, ready: Boolean = false) { context.ensureActive(); report(SyncProgress(text, ready)) }
        if (credentials.isPlaylist) return runPlaylist(db, credentials, includeEpg, ::progress)
        val client = XtreamClient(credentials)
        progress("Signing in…")
        client.account()
        progress("Downloading channels…")
        val liveCategories = AdultFilter.categories(client.liveCategories())
        val channels = AdultFilter.channels(client.liveStreams(), liveCategories)
        // Movies and series are optional (a live-only account has none), but a failure must be said, not hidden:
        // a quiet empty list looked exactly like "this provider has no movies".
        // Null means "could not be loaded": what is already stored is then kept, not wiped.
        val warnings = mutableListOf<String>()
        suspend fun <T> optional(what: String, load: suspend () -> List<T>): List<T>? = try {
            load()
        } catch (e: CancellationException) {
            throw e // the update was stopped (network lost, or restarted): that is not an empty list
        } catch (e: Throwable) {
            val reason = e.message ?: e.javaClass.simpleName
            CrashLog.note(appContext, "Could not load $what", e)
            warnings += "$what: $reason"
            null
        }
        progress("Downloading movie groups…")
        val vodCategories = optional("movie groups") { client.vodCategories() }?.let(AdultFilter::categories)
        progress("Downloading movies…")
        // Without fresh groups the stored ones still tell which titles are adult.
        val movies = optional("movies") { client.vodStreams() }?.let { AdultFilter.media(it, vodCategories ?: db.categories("vod")) }
        progress("Downloading series…")
        val seriesCategories = optional("series groups") { client.seriesCategories() }?.let(AdultFilter::categories)
        val series = optional("series") { client.series() }?.let { AdultFilter.media(it, seriesCategories ?: db.categories("series")) }
        progress("Saving ${channels.size} channels, ${movies?.size ?: 0} movies, ${series?.size ?: 0} series…")
        db.replaceCatalogue(liveCategories, vodCategories, seriesCategories, channels, movies, series)
        if (includeEpg) importGuide(db, client.xmlTvRequest(), client.httpClient, channels) { text, ready -> progress(text, ready) }
        db.putMeta("sync_error", "")
        db.putMeta("sync_warnings", warnings.joinToString("; "))
        return CatalogueCounts(channels.size, movies?.size ?: 0, series?.size ?: 0)
    }

    /** A playlist (M3U) provider: one download gives the channels, the movies and the guide link. */
    private fun runPlaylist(db: PlayerDb, credentials: Credentials, includeEpg: Boolean, progress: (String, Boolean) -> Unit): CatalogueCounts {
        val http = XtreamClient.defaultHttp()
        progress("Downloading the playlist…", false)
        val playlist = http.newCall(okhttp3.Request.Builder().url(credentials.server.trim()).header("User-Agent", credentials.userAgent).build()).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("The playlist server returned HTTP ${response.code}")
            M3uParser.parse(response.body?.byteStream() ?: throw IllegalStateException("The playlist server sent nothing"))
        }
        if (playlist.entries.isEmpty()) throw IllegalStateException("The playlist has no channels in it. Check the link.")
        val built = M3uParser.catalogue(playlist)
        val liveCategories = AdultFilter.categories(built.liveCategories)
        val vodCategories = AdultFilter.categories(built.vodCategories)
        val channels = AdultFilter.channels(built.channels, liveCategories)
        val movies = AdultFilter.media(built.movies, vodCategories)
        progress("Saving ${channels.size} channels and ${movies.size} movies\u2026", false)
        db.replaceStreamUrls(built.urls)
        db.replaceCatalogue(liveCategories, vodCategories, emptyList(), channels, movies, emptyList())
        val guide = credentials.epgUrl.trim().ifBlank { playlist.epgUrl }
        if (includeEpg) {
            if (guide.isBlank()) db.putMeta("epg_status", "no guide link in the playlist")
            else importGuide(db, okhttp3.Request.Builder().url(guide).header("User-Agent", credentials.userAgent).header("Accept-Encoding", "gzip").build(), http, channels, progress)
        }
        db.putMeta("sync_error", "")
        db.putMeta("sync_warnings", "")
        return CatalogueCounts(channels.size, movies.size, 0)
    }

    /** Downloads and imports the XMLTV guide. A guide problem must never discard a good catalogue; the reason is recorded for the screen. */
    private fun importGuide(db: PlayerDb, request: okhttp3.Request, baseHttp: okhttp3.OkHttpClient, channels: List<Channel>, progress: (String, Boolean) -> Unit) {
        progress("Channels are ready. Downloading the TV guide, you can watch meanwhile…", true)
        // A guide problem must never discard a good catalogue; record why instead so the UI can say.
        fun download(http: okhttp3.OkHttpClient): String =
            http.newCall(request).execute().use { response ->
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
                // For the problem report: does the guide keep what already aired (catch-up needs it)?
                val (earliest, past) = db.guideHistory(System.currentTimeMillis())
                CrashLog.note(appContext, "Guide history after import: $past programmes already aired, earliest " +
                    (if (earliest > 0) java.text.SimpleDateFormat("EEE d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(earliest)) else "none"))
                db.tidy()
                DetailsCache.prune(appContext)
                WatchNext.purgeAdult(appContext)
                "$programmes programmes, $matched of ${channels.size} channels matched"
            }
        // Seen on a real provider: the big guide file died part-way with "stream was reset: PROTOCOL_ERROR" (HTTP/2).
        // Try again, then fall back to plain HTTP/1.1, which that server handles.
        val http1 = baseHttp.newBuilder().protocols(listOf(okhttp3.Protocol.HTTP_1_1)).build()
        var status = ""
        val prefs = AppPrefs(appContext)
        // Start with whichever worked last time, so a provider that needs HTTP/1.1 is not tried over HTTP/2 first.
        val http1Attempts = GuideAttempts.http1Flags(prefs.guideHttp1)
        for (attempt in 1..3) {
            val useHttp1 = http1Attempts[attempt - 1]
            try {
                status = download(if (useHttp1) http1 else baseHttp)
                if (prefs.guideHttp1 != useHttp1) prefs.guideHttp1 = useHttp1
                if (attempt > 1) CrashLog.note(appContext, "Guide downloaded on attempt $attempt over ${if (useHttp1) "HTTP/1.1" else "HTTP/2"}: $status")
                break
            } catch (e: CancellationException) {
                throw e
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

    private companion object {
        val gate = Mutex()
    }
}
