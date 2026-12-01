package app.xtrmeplayer.data

import android.content.Context
import android.content.Intent
import android.net.Uri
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
    /** xtrmeplayer://watch/<provider>/<movie|series>/<id>?name=... */
    fun link(providerId: String, kind: String, id: String, name: String = ""): Uri =
        Uri.Builder().scheme("xtrmeplayer").authority("watch").appendPath(providerId).appendPath(kind).appendPath(id)
            .apply { if (name.isNotBlank()) appendQueryParameter("name", name) }.build()

    /** (provider, kind, id, name) from a link made by [link], or null for anything else. */
    fun parse(uri: Uri?): List<String>? {
        if (uri == null || uri.scheme != "xtrmeplayer" || uri.host != "watch") return null
        val parts = uri.pathSegments
        if (parts.size != 3 || parts[1] !in setOf("movie", "series")) return null
        return listOf(parts[0], parts[1], parts[2], uri.getQueryParameter("name").orEmpty())
    }

    /** Called when playback of a movie or episode stops. [key] is the watch key ("movie:ID" or an episode key). */
    fun update(context: Context, key: String, title: String, position: Long, duration: Long, seriesId: String) {
        if (!AppPrefs(context).watchNext) return
        try {
            val provider = ProviderState.activeId(context)
            val db = PlayerDb.get(context)
            val kind: String; val id: String; val image: String; val label: String
            if (key.startsWith("movie:")) {
                kind = "movie"; id = key.removePrefix("movie:")
                image = db.mediaItem("movies", id)?.image.orEmpty(); label = title
            } else if (seriesId.isNotBlank()) {
                kind = "series"; id = seriesId
                val series = db.mediaItem("series", id)
                image = series?.image.orEmpty(); label = series?.name?.ifBlank { title } ?: title
            } else return
            val internal = "$provider:$kind:$id"
            remove(context, internal)
            // A film that is nearly done (or barely started) is not worth a place in the row.
            if (WatchProgress.finished(position, duration) || position < 60_000) return
            val intent = Intent(Intent.ACTION_VIEW, link(provider, kind, id, label)).setPackage(context.packageName)
            val program = WatchNextProgram.Builder()
                .setType(if (kind == "movie") TvContractCompat.WatchNextPrograms.TYPE_MOVIE else TvContractCompat.WatchNextPrograms.TYPE_TV_EPISODE)
                .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                .setLastEngagementTimeUtcMillis(System.currentTimeMillis())
                .setTitle(label)
                .setDurationMillis(duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                .setLastPlaybackPositionMillis(position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                .setInternalProviderId(internal)
                .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_2_3)
                .setIntent(intent)
            if (image.startsWith("http")) program.setPosterArtUri(Uri.parse(image))
            context.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, program.build().toContentValues())
        } catch (_: Exception) { }
    }

    private fun remove(context: Context, internalId: String) {
        context.contentResolver.delete(
            TvContractCompat.WatchNextPrograms.CONTENT_URI,
            "${TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID}=?", arrayOf(internalId),
        )
    }
}
