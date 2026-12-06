package app.xtrmeplayer.data

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.tvprovider.media.tv.PreviewChannel
import androidx.tvprovider.media.tv.PreviewChannelHelper
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat

/**
 * Optional rows on the Android TV / Google TV home screen (Settings > Google TV): Favourite channels, Recent channels and
 * what is On now on them. Selecting a tile starts that channel. Google TV decides where and whether a row is shown; the user
 * can switch each one on under Customize channels. Best-effort: without the TV provider it quietly does nothing.
 */
@android.annotation.SuppressLint("RestrictedApi")
object HomeRows {
    private enum class Row(val key: String, val title: String) {
        FAVOURITES("fav", "XtrmePlayer - favourite channels"),
        RECENT("recent", "XtrmePlayer - recent channels"),
        ON_NOW("now", "XtrmePlayer - on now"),
    }

    private const val MAX = 15
    @Volatile private var last = 0L

    /** Brings the rows up to date (or removes them when switched off), at most once a minute unless [force]. Runs in the background. */
    fun refreshAsync(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (!force && now - last < 60_000) return
        last = now
        Thread { refresh(app) }.start()
    }

    private fun refresh(context: Context) {
        try {
            if (!AppPrefs(context).homeRows) { removeAll(context); return }
            val db = PlayerDb.get(context)
            val hide = true // adult channels never go on the home screen
            val favourites = db.channels(favouritesOnly = true, hideAdult = hide).take(MAX)
            val recent = AppPrefs(context).recentChannels.mapNotNull { db.channel(it) }.filter { !it.adult }.take(MAX)
            val now = System.currentTimeMillis()
            val onNow = (favourites + recent).distinctBy { it.id }.mapNotNull { c ->
                db.nowNext(c, now).firstOrNull { it.start <= now && it.stop > now }?.let { c to it }
            }.take(MAX)
            publish(context, Row.FAVOURITES, favourites.map { Tile(it, it.name, "Live channel", null) })
            publish(context, Row.RECENT, recent.map { Tile(it, it.name, "Live channel", null) })
            publish(context, Row.ON_NOW, onNow.map { (c, p) -> Tile(c, p.title, c.name, p) })
        } catch (e: Exception) {
            CrashLog.note(context, "Home screen rows could not be updated", e)
        }
    }

    private class Tile(val channel: Channel, val title: String, val subtitle: String, val programme: Programme?)

    private fun prefs(context: Context) = context.getSharedPreferences("home_rows", Context.MODE_PRIVATE)

    private fun ensureChannel(context: Context, row: Row): Long {
        val saved = prefs(context).getLong(row.key, -1L)
        if (saved > 0) return saved
        val icon = androidx.core.content.ContextCompat.getDrawable(context, app.xtrmeplayer.R.mipmap.ic_launcher)
        val logo = android.graphics.Bitmap.createBitmap(160, 160, android.graphics.Bitmap.Config.ARGB_8888)
        icon?.setBounds(0, 0, 160, 160)
        icon?.draw(android.graphics.Canvas(logo))
        val channel = PreviewChannel.Builder()
            .setDisplayName(row.title)
            .setAppLinkIntent(Intent(context, app.xtrmeplayer.ui.HubActivity::class.java))
            .setLogo(logo)
            .build()
        val id = PreviewChannelHelper(context).publishChannel(channel)
        prefs(context).edit().putLong(row.key, id).apply()
        return id
    }

    private fun publish(context: Context, row: Row, tiles: List<Tile>) {
        val channelId = ensureChannel(context, row)
        clear(context, channelId)
        val provider = ProviderState.activeId(context)
        tiles.forEach { t ->
            val link = WatchNext.channelLink(provider, t.channel.id, t.channel.name)
            val builder = PreviewProgram.Builder()
                .setChannelId(channelId)
                .setType(TvContractCompat.PreviewPrograms.TYPE_CLIP)
                .setTitle(t.title)
                .setDescription(t.subtitle)
                .setInternalProviderId("${row.key}:${t.channel.id}")
                .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
                .setIntent(Intent(Intent.ACTION_VIEW, link).setPackage(context.packageName))
                .setPosterArtUri(if (t.channel.logo.startsWith("http")) Uri.parse(t.channel.logo)
                    else Uri.parse("android.resource://${context.packageName}/drawable/banner"))
            t.programme?.let {
                builder.setStartTimeUtcMillis(it.start).setEndTimeUtcMillis(it.stop)
            }
            context.contentResolver.insert(TvContractCompat.PreviewPrograms.CONTENT_URI, builder.build().toContentValues())
        }
    }

    /** The provider refuses deletes with a selection, so list the app's own rows and remove those of this channel by id. */
    private fun clear(context: Context, channelId: Long) {
        val uri = TvContractCompat.PreviewPrograms.CONTENT_URI
        val ids = mutableListOf<Long>()
        context.contentResolver.query(uri, arrayOf(android.provider.BaseColumns._ID, TvContractCompat.PreviewPrograms.COLUMN_CHANNEL_ID), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getLong(1) == channelId) ids += c.getLong(0)
        }
        ids.forEach { context.contentResolver.delete(ContentUris.withAppendedId(uri, it), null, null) }
    }

    private fun removeAll(context: Context) {
        val saved = prefs(context)
        Row.values().forEach { row ->
            val id = saved.getLong(row.key, -1L)
            if (id > 0) try { PreviewChannelHelper(context).deletePreviewChannel(id) } catch (_: Exception) {}
        }
        saved.edit().clear().apply()
    }
}
