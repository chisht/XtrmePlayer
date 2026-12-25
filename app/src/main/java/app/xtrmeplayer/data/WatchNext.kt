package app.xtrmeplayer.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.tvprovider.media.tv.PreviewChannel
import androidx.tvprovider.media.tv.PreviewChannelHelper
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram

/**
 * The Continue Watching row on the Android TV / Google TV home screen. Entries are movies and series that were started
 * but not finished; selecting one opens the app on it. Off unless switched on in Settings. Everything here is
 * best-effort: on a device without the TV provider it quietly does nothing.
 */
// The TV provider's builder methods are the documented way to publish to Continue Watching, but lint flags them as library-internal.
@android.annotation.SuppressLint("RestrictedApi")
object WatchNext {
    /** xtrmeplayer://watch/<provider>/<movie|series|episode>/<id>?name=...&series=<series id, for an episode> */
    fun link(providerId: String, kind: String, id: String, name: String = "", seriesId: String = ""): Uri =
        Uri.Builder().scheme("xtrmeplayer").authority("watch").appendPath(providerId).appendPath(kind).appendPath(id)
            .apply {
                if (name.isNotBlank()) appendQueryParameter("name", name)
                if (seriesId.isNotBlank()) appendQueryParameter("series", seriesId)
            }.build()

    /** A live channel, for the optional home-screen rows. */
    fun channelLink(providerId: String, id: String, name: String): Uri = link(providerId, "channel", id, name)

    /** (provider, kind, id, name, series id) from a link made by [link], or null for anything else. */
    fun parse(uri: Uri?): List<String>? {
        if (uri == null || uri.scheme != "xtrmeplayer" || uri.host != "watch") return null
        val parts = uri.pathSegments
        if (parts.size != 3 || parts[1] !in setOf("movie", "series", "episode", "channel")) return null
        return listOf(parts[0], parts[1], parts[2], uri.getQueryParameter("name").orEmpty(), uri.getQueryParameter("series").orEmpty())
    }

    /** Called when playback of a movie or episode stops. [key] is the watch key ("movie:ID" or "episode:ID"). */
    fun update(context: Context, key: String, title: String, position: Long, duration: Long, seriesId: String) {
        if (!AppPrefs(context).watchNext) return
        try {
            val provider = ProviderState.activeId(context)
            val db = PlayerDb.get(context)
            val finished = WatchProgress.finished(position, duration)
            val hideAdult = AppPrefs(context).hideAdult
            if (key.startsWith("movie:")) {
                val id = key.removePrefix("movie:")
                remove(context, "$provider:movie:$id")
                if (hideAdult && db.mediaItem("movies", id)?.adult == true) return
                // A film that is nearly done (or barely started) is not worth a place in the row.
                if (finished || position < 60_000) return
                publish(context, "$provider:movie:$id", TvContractCompat.WatchNextPrograms.TYPE_MOVIE, WATCH_NEXT_CONTINUE, title,
                    db.mediaItem("movies", id)?.image.orEmpty(), position, duration, link(provider, "movie", id, title))
            } else if (key.startsWith("episode:") && seriesId.isNotBlank()) {
                val id = key.removePrefix("episode:")
                val series = db.mediaItem("series", seriesId)
                val show = series?.name.orEmpty()
                if (hideAdult && series?.adult == true) { remove(context, "$provider:episode:$id"); return }
                val episodes = db.episodes(seriesId)
                val index = episodes.indexOfFirst { it.id == id }
                remove(context, "$provider:episode:$id")
                if (finished) {
                    // Done with this episode: offer the next one, from the start. (Not in the list: there is no telling what is next.)
                    if (index < 0) return
                    val next = episodes.getOrNull(index + 1) ?: return
                    publish(context, "$provider:episode:${next.id}", TvContractCompat.WatchNextPrograms.TYPE_TV_EPISODE, WATCH_NEXT_NEXT,
                        "$show  S${next.season} E${next.number}  ${next.title}".trim(), series?.image.orEmpty(), 0, 0,
                        link(provider, "episode", next.id, show, seriesId))
                } else if (position >= 60_000) {
                    publish(context, "$provider:episode:$id", TvContractCompat.WatchNextPrograms.TYPE_TV_EPISODE, WATCH_NEXT_CONTINUE,
                        title.let { if (show.isBlank()) it else "$show  $it" }, series?.image.orEmpty(), position, duration,
                        link(provider, "episode", id, show, seriesId))
                }
            }
        } catch (e: Exception) {
            // Say why in the problem report (Settings): a refused write is otherwise invisible.
            CrashLog.note(context, "Continue Watching could not be updated", e)
        }
    }

    /** Takes the entries for these watch keys ("movie:ID", "episode:ID") off the home screen, after they were cleared from the history. */
    fun forget(context: Context, keys: List<String>) {
        try {
            val provider = ProviderState.activeId(context)
            keys.forEach { remove(context, "$provider:${it}") }
        } catch (e: Exception) { CrashLog.note(context, "Continue Watching could not be updated", e) }
    }

    /** Removes entries for adult titles (when adult content is hidden): they must not appear on the home screen. */
    fun purgeAdult(context: Context) {
        try {
            if (!AppPrefs(context).hideAdult) return
            val provider = ProviderState.activeId(context)
            val db = PlayerDb.get(context)
            val uri = TvContractCompat.WatchNextPrograms.CONTENT_URI
            val doomed = mutableListOf<Long>()
            context.contentResolver.query(uri, arrayOf(android.provider.BaseColumns._ID, TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val parts = (c.getString(1) ?: continue).split(":")
                    if (parts.size != 3 || parts[0] != provider) continue
                    val adult = when (parts[1]) {
                        "movie" -> db.mediaItem("movies", parts[2])?.adult == true
                        "episode" -> db.seriesOfEpisode(parts[2]).takeIf { it.isNotBlank() }?.let { db.mediaItem("series", it)?.adult } == true
                        else -> false
                    }
                    if (adult) doomed += c.getLong(0)
                }
            }
            doomed.forEach { context.contentResolver.delete(android.content.ContentUris.withAppendedId(uri, it), null, null) }
        } catch (e: Exception) { CrashLog.note(context, "Continue Watching could not be updated", e) }
    }

    /** Adds a sample entry and says what happened, for the Settings test button. */
    fun selfTest(context: Context): String = try {
        val provider = ProviderState.activeId(context)
        publish(context, "$provider:test", TvContractCompat.WatchNextPrograms.TYPE_MOVIE, WATCH_NEXT_CONTINUE, "XtrmePlayer test entry", "",
            120_000, 3_600_000, link(provider, "movie", "0", "Test"))
        val count = context.contentResolver.query(TvContractCompat.WatchNextPrograms.CONTENT_URI, arrayOf(TvContractCompat.WatchNextPrograms.COLUMN_TITLE), null, null, null)
            ?.use { it.count } ?: -1
        "Added a test entry named \"XtrmePlayer test entry\". Entries from this app in the system now: $count.\n\n" +
            "The app's own home-screen channel is channel ${try { ensureChannel(context) } catch (e: Exception) { "(not created: ${e.message})" }}. " +
            "If it does not appear on the Google TV home screen (it can take a minute), open Settings > Accounts & Sign In > your account > " +
            "Apps / Continue watching, and make sure XtrmePlayer is allowed to add to it."
    } catch (e: Exception) {
        "Could not add it: ${e.javaClass.simpleName}: ${e.message}"
    }

    /**
     * The app's own home-screen channel ("Continue watching"). Android TV lists an app under Customize channels only once it
     * has published one, and it also gives Google TV a second place to show the same entries.
     */
    fun ensureChannel(context: Context): Long {
        val prefs = context.getSharedPreferences("watchnext", Context.MODE_PRIVATE)
        val saved = prefs.getLong("channel", -1L)
        if (saved > 0) return saved
        val icon = androidx.core.content.ContextCompat.getDrawable(context, app.xtrmeplayer.R.mipmap.ic_launcher)
        val logo = android.graphics.Bitmap.createBitmap(160, 160, android.graphics.Bitmap.Config.ARGB_8888)
        icon?.setBounds(0, 0, 160, 160)
        icon?.draw(android.graphics.Canvas(logo))
        val channel = PreviewChannel.Builder()
            .setDisplayName("XtrmePlayer - continue watching")
            .setAppLinkIntent(Intent(context, app.xtrmeplayer.ui.HubActivity::class.java))
            .setLogo(logo)
            .build()
        val id = PreviewChannelHelper(context).publishDefaultChannel(channel)
        prefs.edit().putLong("channel", id).apply()
        return id
    }

    private const val WATCH_NEXT_CONTINUE = 0
    private const val WATCH_NEXT_NEXT = 1

    private fun publish(context: Context, internalId: String, type: Int, watchNextType: Int, label: String, image: String,
                        position: Long, duration: Long, uri: Uri) {
        // One entry per item: a second publish of the same thing (the Settings test pressed twice, a film stopped again)
        // replaced nothing before and showed up twice on the home screen.
        try { remove(context, internalId) } catch (_: Exception) { }
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(context.packageName)
        val program = WatchNextProgram.Builder()
            .setType(type)
            .setWatchNextType(if (watchNextType == WATCH_NEXT_NEXT) TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT
                else TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
            .setLastEngagementTimeUtcMillis(System.currentTimeMillis())
            .setTitle(label)
            .setInternalProviderId(internalId)
            .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_2_3)
            .setIntent(intent)
        if (duration > 0) {
            program.setDurationMillis(duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            program.setLastPlaybackPositionMillis(position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
        // Google TV drops entries without a picture, so fall back to the app banner.
        program.setPosterArtUri(if (image.startsWith("http")) Uri.parse(image)
            else Uri.parse("android.resource://${context.packageName}/drawable/banner"))
        context.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, program.build().toContentValues())
        // Entries go to Continue Watching only: also filling the app's own channel showed every title twice on the home screen.
    }

    private fun publishToChannel(context: Context, internalId: String, type: Int, label: String, image: String,
                                 position: Long, duration: Long, intent: Intent) {
        try {
            val channel = ensureChannel(context)
            removeFromChannel(context, internalId)
            val program = PreviewProgram.Builder()
                .setChannelId(channel)
                .setType(type)
                .setTitle(label)
                .setInternalProviderId(internalId)
                .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_2_3)
                .setIntent(intent)
            if (duration > 0) {
                program.setDurationMillis(duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                program.setLastPlaybackPositionMillis(position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }
            program.setPosterArtUri(if (image.startsWith("http")) Uri.parse(image)
                else Uri.parse("android.resource://${context.packageName}/drawable/banner"))
            context.contentResolver.insert(TvContractCompat.PreviewPrograms.CONTENT_URI, program.build().toContentValues())
        } catch (e: Exception) {
            CrashLog.note(context, "Home screen channel could not be updated", e)
        }
    }

    private fun removeFromChannel(context: Context, internalId: String) =
        deleteOwn(context, TvContractCompat.PreviewPrograms.CONTENT_URI, TvContractCompat.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID, internalId)

    /**
     * The TV provider refuses a delete (or query) with a selection from an app ("Selection not allowed"), but lets it list
     * its own rows and delete them one by one by id.
     */
    private fun deleteOwn(context: Context, uri: Uri, column: String, value: String) {
        val ids = mutableListOf<Long>()
        context.contentResolver.query(uri, arrayOf(android.provider.BaseColumns._ID, column), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == value) ids += c.getLong(0)
        }
        ids.forEach { context.contentResolver.delete(android.content.ContentUris.withAppendedId(uri, it), null, null) }
    }

    private fun remove(context: Context, internalId: String) {
        try { removeFromChannel(context, internalId) } catch (_: Exception) {}
        deleteOwn(context, TvContractCompat.WatchNextPrograms.CONTENT_URI, TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, internalId)
    }
}
