package app.xtrmeplayer.data

import android.content.Context
import app.xtrmeplayer.net.XtreamClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Now/next and schedules for a channel. Reads the imported XMLTV guide first (matching by guide id,
 * then by channel name) and, when that has nothing, asks the provider for the channel's own listing,
 * a few at a time, caching the answer so scrolling a long list stays light.
 */
class EpgRepository private constructor(context: Context, val dbFile: String) {
    private val appContext = context.applicationContext
    private val db = PlayerDb.get(appContext)
    private val remote = ConcurrentHashMap<String, Pair<Long, List<Programme>>>()
    private val archiveCache = ConcurrentHashMap<String, Pair<Long, List<Programme>>>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val archiveNoted = ConcurrentHashMap.newKeySet<String>()
    private val gate = Semaphore(3)

    private fun client(): XtreamClient? = try {
        CredentialStore(appContext).load().takeIf { it.configured && !it.isPlaylist }?.let { XtreamClient(it) }
    } catch (_: Exception) { null }

    private fun cached(channel: Channel, now: Long): List<Programme> =
        remote[channel.id]?.takeIf { now - it.first < TTL_MS }?.second?.filter { it.stop > now } ?: emptyList()

    /** Fast, main-thread-safe lookup: guide first, then whatever the provider already told us. */
    fun nowNext(channel: Channel, now: Long = System.currentTimeMillis()): List<Programme> =
        db.nowNext(channel, now).ifEmpty { cached(channel, now).take(2) }

    // Now/next for each channel, kept for a short while: a long list asks for the same rows again and again while it is
    // scrolled, and each answer is a database query (and the provider fallback a network request).
    private val nowNextCache = ConcurrentHashMap<String, Pair<Long, List<Programme>>>()

    /** The remembered now/next for [channel], or null when it has to be looked up (see [loadNowNext]). Cheap and safe on the main thread. */
    fun cachedNowNext(channel: Channel, now: Long = System.currentTimeMillis()): List<Programme>? =
        nowNextCache[channel.id]?.takeIf { it.first > now }?.second

    /** Looks up now/next (database, then the provider's answer if there is one) and remembers it. Call off the main thread. */
    fun loadNowNext(channel: Channel, now: Long = System.currentTimeMillis()): List<Programme> {
        val list = nowNext(channel, now)
        val until = minOf(list.firstOrNull()?.stop ?: Long.MAX_VALUE, now + (if (list.isEmpty()) 30_000L else 120_000L))
        nowNextCache[channel.id] = until to list
        return list
    }

    /** True when a provider lookup could still add something for this channel. */
    fun canFetch(channel: Channel): Boolean {
        // An old answer is asked for again; it used to block every later lookup, so now/next vanished after ten minutes.
        val fresh = remote[channel.id]?.let { System.currentTimeMillis() - it.first < TTL_MS } == true
        return !fresh && db.epgKey(channel) == null
    }

    /** Fetch the provider's listing for [channel] in the background, then call [onDone] on the caller's dispatcher. */
    fun request(scope: CoroutineScope, channel: Channel, onDone: () -> Unit) {
        if (!canFetch(channel) || !inFlight.add(channel.id)) return
        scope.launch {
            try {
                gate.withPermit {
                    val listing = withContext(Dispatchers.IO) {
                        try { client()?.shortEpg(channel.id, 8) ?: emptyList() } catch (_: Exception) { emptyList() }
                    }
                    remote[channel.id] = System.currentTimeMillis() to listing
                    nowNextCache.remove(channel.id)
                }
                onDone()
            } finally { inFlight.remove(channel.id) }
        }
    }

    /**
     * Programmes between [from] and [to] for a schedule view. For a channel with an archive, a window that reaches into
     * the past also takes the provider's archive listing, since that is what can be replayed.
     */
    suspend fun schedule(channel: Channel, from: Long, to: Long): List<Programme> {
        val base = scheduleFromGuide(channel, from, to)
        val now = System.currentTimeMillis()
        if (!channel.archive || from >= now - 30 * 60_000L) return base
        val archive = archiveListing(channel).filter { it.stop > from && it.start < to }
        return Catchup.merge(base, archive, now, Catchup.windowStart(channel, now) ?: 0L)
    }

    private suspend fun archiveListing(channel: Channel): List<Programme> {
        val now = System.currentTimeMillis()
        archiveCache[channel.id]?.takeIf { now - it.first < TTL_MS }?.let { return it.second }
        val listing = withContext(Dispatchers.IO) {
            gate.withPermit { try { client()?.archiveEpg(channel.id) ?: emptyList() } catch (_: Exception) { emptyList() } }
        }
        archiveCache[channel.id] = now to listing
        // Once per channel per run: what the provider's archive listing gave, so a catch-up that stops short can be explained.
        if (archiveNoted.add(channel.id)) {
            val earliest = listing.minByOrNull { it.start }?.start
            CrashLog.note(appContext, "Archive listing for ${channel.name}: ${listing.size} programmes, earliest " +
                (earliest?.let { java.text.SimpleDateFormat("EEE d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it)) } ?: "none") +
                "; the channel's archive is ${if (channel.archiveDays > 0) "${channel.archiveDays} days" else "of unknown length"}")
        }
        return listing
    }

    private suspend fun scheduleFromGuide(channel: Channel, from: Long, to: Long): List<Programme> {
        val guide = withContext(Dispatchers.IO) { db.programmes(channel, from, to) }
        if (guide.isNotEmpty()) return guide
        val now = System.currentTimeMillis()
        remote[channel.id]?.takeIf { now - it.first < TTL_MS }?.let { entry ->
            return entry.second.filter { it.stop > from && it.start < to }
        }
        val listing = withContext(Dispatchers.IO) {
            gate.withPermit { try { client()?.shortEpg(channel.id, 12) ?: emptyList() } catch (_: Exception) { emptyList() } }
        }
        remote[channel.id] = now to listing
        return listing.filter { it.stop > from && it.start < to }
    }

    companion object {
        private const val TTL_MS = 10 * 60_000L
        @Volatile private var instance: EpgRepository? = null
        fun get(context: Context): EpgRepository {
            val file = ProviderState.dbFile(context)
            instance?.takeIf { it.dbFile == file }?.let { return it }
            return synchronized(this) { instance?.takeIf { it.dbFile == file } ?: EpgRepository(context, file).also { instance = it } }
        }
    }
}
