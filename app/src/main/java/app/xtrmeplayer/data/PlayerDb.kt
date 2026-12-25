package app.xtrmeplayer.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class PlayerDb private constructor(context: Context, val fileName: String) : SQLiteOpenHelper(context, fileName, null, 6) {
    // SQLiteOpenHelper takes the lock on `this` for every getReadableDatabase()/getWritableDatabase() call, so a long
    // synchronized write on this object froze every read on the screen until it finished. Writers use their own lock.
    private val writeLock = Any()
    private val appContext = context.applicationContext

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(false)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE categories(kind TEXT NOT NULL,id TEXT NOT NULL,name TEXT NOT NULL,pos INTEGER NOT NULL,adult INTEGER DEFAULT 0,PRIMARY KEY(kind,id))")
        db.execSQL("CREATE TABLE channels(id TEXT PRIMARY KEY,num INTEGER,name TEXT,logo TEXT,epg_id TEXT,category_id TEXT,pos INTEGER,archive INTEGER DEFAULT 0,archive_days INTEGER DEFAULT 0,adult INTEGER DEFAULT 0)")
        db.execSQL("CREATE TABLE movies(id TEXT PRIMARY KEY,name TEXT,image TEXT,category_id TEXT,extension TEXT,plot TEXT,rating TEXT,pos INTEGER,adult INTEGER DEFAULT 0)")
        db.execSQL("CREATE TABLE series(id TEXT PRIMARY KEY,name TEXT,image TEXT,category_id TEXT,plot TEXT,rating TEXT,pos INTEGER,adult INTEGER DEFAULT 0)")
        db.execSQL("CREATE TABLE episodes(id TEXT PRIMARY KEY,series_id TEXT,season INTEGER,number INTEGER,title TEXT,extension TEXT,plot TEXT,image TEXT,air_date TEXT DEFAULT '')")
        db.execSQL("CREATE TABLE programmes(channel TEXT,start INTEGER,stop INTEGER,title TEXT,description TEXT)")
        db.execSQL("CREATE INDEX programmes_lookup ON programmes(channel,start)")
        db.execSQL("CREATE TABLE epg_names${EPG_NAMES_SCHEMA}")
        db.execSQL("CREATE TABLE favourites(channel_id TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY,value TEXT)")
        db.execSQL(WATCH_SCHEMA)
        db.execSQL(STREAM_URLS_SCHEMA)
        createIndexes(db)
    }

    override fun onOpen(db: SQLiteDatabase) {
        // Without WAL, reads wait for a running write: the screen would lag during an update. Say so if that happens.
        if (!db.isWriteAheadLoggingEnabled) CrashLog.note(appContext, "Database is not in WAL mode: reads can wait for writes")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // Adult flags are filled in by the next catalogue sync.
            listOf("categories", "channels", "movies", "series").forEach {
                db.execSQL("ALTER TABLE $it ADD COLUMN adult INTEGER DEFAULT 0")
            }
        }
        if (oldVersion < 3) db.execSQL("CREATE TABLE IF NOT EXISTS epg_names${EPG_NAMES_SCHEMA}")
        if (oldVersion < 4) db.execSQL(WATCH_SCHEMA)
        if (oldVersion < 5) db.execSQL(STREAM_URLS_SCHEMA)
        if (oldVersion < 6) {
            // Plots and pictures of episodes now live in a compressed cache file per series; the table keeps the lean part.
            db.execSQL("ALTER TABLE episodes ADD COLUMN air_date TEXT DEFAULT ''")
            db.execSQL("UPDATE episodes SET plot='', image=''")
        }
    }

    private fun createIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX channels_category ON channels(category_id,pos)")
        db.execSQL("CREATE INDEX movies_category ON movies(category_id,pos)")
        db.execSQL("CREATE INDEX series_category ON series(category_id,pos)")
        db.execSQL("CREATE INDEX episodes_series ON episodes(series_id,season,number)")
    }

    /** Goes up whenever the channel lists or favourites change, so a screen can tell whether what it shows is still right. */
    val changes = java.util.concurrent.atomic.AtomicInteger()

    /** Replaces the lists. A null list is one that could not be downloaded this time: what is stored stays. */
    fun replaceCatalogue(
        liveCategories: List<Category>, vodCategories: List<Category>?, seriesCategories: List<Category>?,
        channels: List<Channel>, movies: List<MediaItem>?, series: List<MediaItem>?,
    ) = synchronized(writeLock) {
        replaceCatalogueLocked(liveCategories, vodCategories, seriesCategories, channels, movies, series)
    }

    private fun replaceCatalogueLocked(
        liveCategories: List<Category>, vodCategories: List<Category>?, seriesCategories: List<Category>?,
        channels: List<Channel>, movies: List<MediaItem>?, series: List<MediaItem>?,
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("channels", null, null)
            if (movies != null) db.delete("movies", null, null)
            if (series != null) db.delete("series", null, null)
            for ((kind, items) in listOf("live" to liveCategories, "vod" to vodCategories, "series" to seriesCategories)) {
                if (items == null) continue
                db.delete("categories", "kind=?", arrayOf(kind))
                insertCategories(db, kind, items)
            }
            channels.forEach { channel ->
                db.insertWithOnConflict("channels", null, ContentValues().apply {
                    put("id", channel.id); put("num", channel.number); put("name", channel.name)
                    put("logo", channel.logo); put("epg_id", channel.epgId)
                    put("category_id", channel.categoryId); put("pos", channel.position)
                    put("archive", channel.archive); put("archive_days", channel.archiveDays); put("adult", channel.adult)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            movies?.forEach { insertMedia(db, "movies", it) }
            series?.forEach { insertMedia(db, "series", it) }
            putMeta(db, "last_sync", System.currentTimeMillis().toString())
            db.setTransactionSuccessful()
        } finally { db.endTransaction(); changes.incrementAndGet() }
    }

    private fun insertCategories(db: SQLiteDatabase, kind: String, items: List<Category>) {
        items.forEach { category ->
            db.insertWithOnConflict("categories", null, ContentValues().apply {
                put("kind", kind); put("id", category.id); put("name", category.name); put("pos", category.position)
                put("adult", category.adult)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private fun insertMedia(db: SQLiteDatabase, table: String, item: MediaItem) {
        db.insertWithOnConflict(table, null, ContentValues().apply {
            put("id", item.id); put("name", item.name); put("image", item.image)
            put("category_id", item.categoryId); put("plot", item.plot); put("rating", item.rating)
            put("pos", item.position); put("adult", item.adult)
            if (table == "movies") put("extension", item.extension)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * Housekeeping after a refresh: episodes of series the provider no longer lists go, and the database file gives back the
     * space of everything replaced (SQLite keeps freed pages in the file; the old guide and catalogue are dropped each refresh).
     */
    fun tidy() = synchronized(writeLock) {
        val db = writableDatabase
        try {
            db.execSQL("DELETE FROM episodes WHERE series_id NOT IN (SELECT id FROM series)")
            val free = db.compileStatement("PRAGMA freelist_count").simpleQueryForLong()
            val pages = db.compileStatement("PRAGMA page_count").simpleQueryForLong()
            if (free > 500 && free * 5 > pages) db.execSQL("VACUUM")
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        } catch (e: Exception) {
            CrashLog.note(appContext, "Storage tidy-up skipped: ${e.message}")
        }
    }

    fun replaceEpisodes(seriesId: String, episodes: List<Episode>) = synchronized(writeLock) {
        replaceEpisodesLocked(seriesId, episodes)
    }

    private fun replaceEpisodesLocked(seriesId: String, episodes: List<Episode>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("episodes", "series_id=?", arrayOf(seriesId))
            episodes.forEach { episode ->
                db.insertWithOnConflict("episodes", null, ContentValues().apply {
                    put("id", episode.id); put("series_id", episode.seriesId); put("season", episode.season)
                    put("number", episode.number); put("title", episode.title); put("extension", episode.extension)
                    put("plot", ""); put("image", ""); put("air_date", episode.airDate)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** [kind] is "live", "vod" or "series". */
    fun categories(kind: String, hideAdult: Boolean = false): List<Category> = readableDatabase.rawQuery(
        "SELECT id,name,pos,adult FROM categories WHERE kind=? ORDER BY pos", arrayOf(kind)
    ).use { cursor -> cursor.map { Category(it.string(0), it.string(1), it.int(2), it.int(3) != 0) } }
        .filterNot { hideAdult && it.adult }

    fun channels(categoryId: String? = null, favouritesOnly: Boolean = false, hideAdult: Boolean = false): List<Channel> {
        val where = mutableListOf<String>()
        val args = mutableListOf<String>()
        // The Favourites group is not a provider category ("fav"), so it must not also filter on one.
        if (!favouritesOnly && !categoryId.isNullOrBlank() && categoryId != "*") { where += "c.category_id=?"; args += categoryId }
        if (favouritesOnly) where += "EXISTS(SELECT 1 FROM favourites f WHERE f.channel_id=c.id)"
        val sql = "SELECT c.*,EXISTS(SELECT 1 FROM favourites f WHERE f.channel_id=c.id) FROM channels c" +
            (if (where.isEmpty()) "" else " WHERE " + where.joinToString(" AND ")) + " ORDER BY c.pos"
        val result = readableDatabase.rawQuery(sql, args.toTypedArray()).use { cursor -> cursor.map { it.channel() } }
        return if (hideAdult) result.filterNot { it.adult } else result
    }

    fun firstChannelId(): String? = readableDatabase.rawQuery("SELECT id FROM channels ORDER BY pos LIMIT 1", null).use { if (it.moveToFirst()) it.getString(0) else null }

    fun channel(id: String): Channel? = readableDatabase.rawQuery(
        "SELECT c.*,EXISTS(SELECT 1 FROM favourites f WHERE f.channel_id=c.id) FROM channels c WHERE c.id=? LIMIT 1",
        arrayOf(id),
    ).use { if (it.moveToFirst()) it.channel() else null }

    /** At most [limit] titles: a whole provider catalogue (100k+ films with plots) does not fit in a TV's app heap. Use search for the rest. */
    fun media(kind: String, categoryId: String? = null, hideAdult: Boolean = false, limit: Int = MEDIA_LIST_LIMIT): List<MediaItem> {
        val table = if (kind == "movies") "movies" else "series"
        val filter = !categoryId.isNullOrBlank() && categoryId != "*"
        val result = readableDatabase.rawQuery(
            "SELECT * FROM $table" + (if (filter) " WHERE category_id=?" else "") + " ORDER BY pos LIMIT $limit",
            if (filter) arrayOf(categoryId) else emptyArray(),
        ).use { cursor -> cursor.map { it.media(table) } }
        return if (hideAdult) result.filterNot { it.adult } else result
    }

    fun mediaItem(kind: String, id: String): MediaItem? {
        val table = if (kind == "movies") "movies" else "series"
        return readableDatabase.rawQuery("SELECT * FROM $table WHERE id=? LIMIT 1", arrayOf(id)).use {
            if (it.moveToFirst()) it.media(table) else null
        }
    }

    fun episodes(seriesId: String): List<Episode> = readableDatabase.rawQuery(
        "SELECT * FROM episodes WHERE series_id=? ORDER BY season,number", arrayOf(seriesId)
    ).use { cursor -> cursor.map {
        Episode(it.string(0), it.string(1), it.int(2), it.int(3), it.string(4), it.string(5), it.string(6), it.string(7), airDate = it.string(8))
    } }

    /** Adds or removes a favourite. Looks and changes on the same connection, under the write lock, so two quick presses cannot race. */
    fun toggleFavourite(id: String): Boolean = synchronized(writeLock) {
        val database = writableDatabase
        changes.incrementAndGet()
        val favourite = database.rawQuery("SELECT 1 FROM favourites WHERE channel_id=?", arrayOf(id)).use { it.moveToFirst() }
        if (favourite) database.delete("favourites", "channel_id=?", arrayOf(id))
        else database.insert("favourites", null, ContentValues().apply { put("channel_id", id) })
        !favourite
    }

    private fun hasProgrammes(key: String): Boolean = key.isNotBlank() && readableDatabase.rawQuery(
        "SELECT 1 FROM programmes WHERE channel=? LIMIT 1", arrayOf(key),
    ).use { it.moveToFirst() }

    /**
     * The XMLTV channel id that holds this channel's guide: its own epg_channel_id when the guide has
     * data for it, otherwise a guide channel with the same (normalised) display name.
     */
    fun epgKey(channel: Channel): String? {
        val own = channel.epgId.lowercase()
        if (hasProgrammes(own)) return own
        val name = epgName(channel.name)
        if (name.isEmpty()) return null
        val byName = readableDatabase.rawQuery("SELECT channel FROM epg_names WHERE name=?", arrayOf(name)).use {
            if (it.moveToFirst()) it.string(0) else null
        }
        return byName?.takeIf { hasProgrammes(it) }
    }

    fun nowNext(channel: Channel, now: Long = System.currentTimeMillis()): List<Programme> =
        epgKey(channel)?.let { nowNext(it, now) } ?: emptyList()

    fun programmes(channel: Channel, from: Long, to: Long): List<Programme> =
        epgKey(channel)?.let { programmes(it, from, to) } ?: emptyList()

    fun nowNext(epgId: String, now: Long = System.currentTimeMillis()): List<Programme> {
        if (epgId.isBlank()) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT channel,start,stop,title,description FROM programmes WHERE channel=? AND stop>? ORDER BY start LIMIT 2",
            arrayOf(epgId.lowercase(), now.toString()),
        ).use { cursor -> cursor.map { it.programme() } }
    }

    fun programmes(epgId: String, from: Long, to: Long): List<Programme> {
        if (epgId.isBlank()) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT channel,start,stop,title,description FROM programmes WHERE channel=? AND stop>? AND start<? ORDER BY start",
            arrayOf(epgId.lowercase(), from.toString(), to.toString()),
        ).use { cursor -> cursor.map { it.programme() } }
    }

    /** Channels that have guide data, by their own id or by name. */
    fun epgMatchedChannels(): Int = channels().count { epgKey(it) != null }

    fun meta(key: String): String = readableDatabase.rawQuery("SELECT value FROM meta WHERE key=?", arrayOf(key)).use {
        if (it.moveToFirst()) it.string(0) else ""
    }

    // ------------------------------------------------------------------ search

    /** A LIKE pattern for "contains [q]" with the wildcard characters in the text made literal. */
    private fun containing(q: String) = "%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    fun searchChannels(q: String, hideAdult: Boolean, limit: Int = 200): List<Channel> {
        if (q.isBlank()) return emptyList()
        val rows = readableDatabase.rawQuery(
            "SELECT c.*,EXISTS(SELECT 1 FROM favourites f WHERE f.channel_id=c.id) FROM channels c " +
                "WHERE c.name LIKE ? ESCAPE '\\' ORDER BY c.pos LIMIT ?", arrayOf(containing(q), limit.toString()),
        ).use { cursor -> cursor.map { it.channel() } }
        return if (hideAdult) rows.filterNot { it.adult } else rows
    }

    fun searchMedia(kind: String, q: String, hideAdult: Boolean, limit: Int = 200): List<MediaItem> {
        if (q.isBlank()) return emptyList()
        val table = if (kind == "movies") "movies" else "series"
        val rows = readableDatabase.rawQuery(
            "SELECT * FROM $table WHERE name LIKE ? ESCAPE '\\' ORDER BY pos LIMIT ?", arrayOf(containing(q), limit.toString()),
        ).use { cursor -> cursor.map { it.media(table) } }
        return if (hideAdult) rows.filterNot { it.adult } else rows
    }

    /** Programmes whose title contains [q] and that have not finished yet. `channelId` is the XMLTV channel key. */
    fun programmesMatching(q: String, from: Long, limit: Int = 400): List<Programme> {
        if (q.isBlank()) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT channel,start,stop,title,description FROM programmes WHERE title LIKE ? ESCAPE '\\' AND stop>? ORDER BY start LIMIT ?",
            arrayOf(containing(q), from.toString(), limit.toString()),
        ).use { cursor -> cursor.map { it.programme() } }
    }

    /** Programmes whose title contains [q] that ended between [from] and [now], the latest first: the candidates for a replay. */
    fun programmesEnded(q: String, from: Long, now: Long, limit: Int = 400): List<Programme> {
        if (q.isBlank()) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT channel,start,stop,title,description FROM programmes WHERE title LIKE ? ESCAPE '\\' AND stop>? AND stop<=? ORDER BY start DESC LIMIT ?",
            arrayOf(containing(q), from.toString(), now.toString(), limit.toString()),
        ).use { cursor -> cursor.map { it.programme() } }
    }

    /** The normalised display names the XMLTV file gave this guide channel (used to find channels without a guide id). */
    fun epgNamesFor(channelKey: String): List<String> = readableDatabase.rawQuery(
        "SELECT name FROM epg_names WHERE channel=?", arrayOf(channelKey.lowercase()),
    ).use { cursor -> cursor.map { it.string(0) } }

    /** Start of the earliest stored programme (0 when none) and how many started before [before]: the guide's history. */
    fun guideHistory(before: Long): Pair<Long, Long> = readableDatabase.rawQuery("SELECT COALESCE(MIN(start),0), COUNT(*) FROM programmes WHERE start < ?", arrayOf(before.toString())).use {
        if (it.moveToFirst()) it.getLong(0) to it.getLong(1) else 0L to 0L
    }

    fun favouriteIds(): List<String> = readableDatabase.rawQuery("SELECT channel_id FROM favourites", null).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }

    fun addFavourites(ids: List<String>) = synchronized(writeLock) {
        changes.incrementAndGet()
        val database = writableDatabase
        database.beginTransaction()
        try {
            ids.forEach { database.insertWithOnConflict("favourites", null, ContentValues().apply { put("channel_id", it) }, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE) }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
    }

    fun programmeCount(): Long = readableDatabase.rawQuery("SELECT COUNT(*) FROM programmes", null).use {
        if (it.moveToFirst()) it.getLong(0) else 0
    }

    // ------------------------------------------------------------------ watch tracking (kept across catalogue refreshes)

    /** Saves how far a movie or episode has played. Finishing it marks it watched. */
    fun saveWatch(key: String, title: String, positionMs: Long, durationMs: Long, seriesId: String = "") = synchronized(writeLock) {
        val done = WatchProgress.finished(positionMs, durationMs)
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO watch(key,title,position_ms,duration_ms,watched,updated,series_id) VALUES (?,?,?,?,?,?,?)",
            arrayOf(key, title, if (done) 0L else positionMs, durationMs, if (done) 1 else 0, System.currentTimeMillis(), seriesId),
        )
    }

    fun setWatched(key: String, title: String, watched: Boolean, seriesId: String = "") = synchronized(writeLock) {
        if (!watched) { writableDatabase.execSQL("DELETE FROM watch WHERE key=?", arrayOf(key)); return@synchronized }
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO watch(key,title,position_ms,duration_ms,watched,updated,series_id) VALUES (?,?,0,0,1,?,?)",
            arrayOf(key, title, System.currentTimeMillis(), seriesId),
        )
    }

    fun watch(key: String): WatchState? = readableDatabase.rawQuery(
        "SELECT key,title,position_ms,duration_ms,watched,updated,series_id FROM watch WHERE key=?", arrayOf(key),
    ).use { if (it.moveToFirst()) it.watchState() else null }

    /** Everything remembered for one kind ("movie" or "episode"), by item id. */
    fun watchMap(kind: String): Map<String, WatchState> = readableDatabase.rawQuery(
        "SELECT key,title,position_ms,duration_ms,watched,updated,series_id FROM watch WHERE key LIKE ?", arrayOf("$kind:%"),
    ).use { c -> c.map { it.watchState() }.associateBy { it.key.substringAfter(':') } }

    /** Ids to show under "Continue watching", newest first: movie ids, or series ids for episodes in progress. Adult titles are left out with [hideAdult]. */
    fun continueIds(kind: String, limit: Int = 60, hideAdult: Boolean = false): List<String> {
        val movies = kind == "movies"
        val rows = readableDatabase.rawQuery(
            "SELECT key,series_id FROM watch WHERE watched=0 AND position_ms>=30000 AND key LIKE ? ORDER BY updated DESC LIMIT ?",
            arrayOf(if (movies) "movie:%" else "episode:%", (limit * 4).toString()),
        ).use { c -> c.map { it.string(0) to it.string(1) } }
        val ids = rows.map { (key, series) -> if (movies) key.substringAfter(':') else series }.filter { it.isNotBlank() }.distinct()
        val adult = if (hideAdult) adultIds(if (movies) "movies" else "series") else emptySet()
        return ids.filterNot { it in adult }.take(limit)
    }

    private fun adultIds(table: String): Set<String> =
        readableDatabase.rawQuery("SELECT id FROM $table WHERE adult=1", null).use { c -> c.map { it.string(0) }.toSet() }

    /** Forgets everything watched of one series; returns the watch keys that were removed. */
    fun clearSeriesWatch(seriesId: String): List<String> = synchronized(writeLock) {
        val keys = writableDatabase.rawQuery("SELECT key FROM watch WHERE series_id=?", arrayOf(seriesId)).use { c -> c.map { it.string(0) } }
        writableDatabase.execSQL("DELETE FROM watch WHERE series_id=?", arrayOf(seriesId))
        keys
    }

    /** The series an episode belongs to, from the stored episode list ("" when unknown). */
    fun seriesOfEpisode(episodeId: String): String =
        readableDatabase.rawQuery("SELECT series_id FROM episodes WHERE id=? LIMIT 1", arrayOf(episodeId)).use { if (it.moveToFirst()) it.string(0) else "" }

    /** Replaces the links of a playlist provider (empty for a provider that builds its links from stream ids). */
    fun replaceStreamUrls(urls: Map<String, String>) = synchronized(writeLock) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("stream_urls", null, null)
            val insert = db.compileStatement("INSERT OR REPLACE INTO stream_urls(id,url) VALUES(?,?)")
            urls.forEach { (id, url) -> insert.clearBindings(); insert.bindString(1, id); insert.bindString(2, url); insert.executeInsert() }
            insert.close()
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun streamUrl(id: String): String? = readableDatabase.rawQuery("SELECT url FROM stream_urls WHERE id=?", arrayOf(id)).use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    fun lastSync(): Long = readableDatabase.rawQuery("SELECT value FROM meta WHERE key='last_sync'", null).use {
        if (it.moveToFirst()) it.string(0).toLongOrNull() ?: 0 else 0
    }

    fun putMeta(key: String, value: String) = synchronized(writeLock) { putMeta(writableDatabase, key, value) }
    private fun putMeta(db: SQLiteDatabase, key: String, value: String) {
        db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", key); put("value", value) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    companion object {
        /** A playlist (M3U) provider has no stream ids to build links from: each channel or movie carries its own link. */
        const val STREAM_URLS_SCHEMA = "CREATE TABLE IF NOT EXISTS stream_urls(id TEXT PRIMARY KEY,url TEXT NOT NULL)"
        const val WATCH_SCHEMA = "CREATE TABLE IF NOT EXISTS watch(key TEXT PRIMARY KEY,title TEXT,position_ms INTEGER,duration_ms INTEGER,watched INTEGER DEFAULT 0,updated INTEGER,series_id TEXT DEFAULT '')"
        const val MEDIA_LIST_LIMIT = 50_000
        @Volatile private var instance: PlayerDb? = null
        // One helper per file for the life of the app. A background update can still be writing to a provider's file after
        // switching away and back; a second helper on the same file would run into "database is locked".
        private val open = HashMap<String, PlayerDb>()
        /** The database in use right now, if any (for code that has no context at hand). */
        fun current(): PlayerDb? = instance
        /** The database of the active provider; each provider has its own file. Switching provider switches the file. */
        fun get(context: Context): PlayerDb {
            val file = ProviderState.dbFile(context)
            instance?.takeIf { it.fileName == file }?.let { return it }
            return get(context, file).also { instance = it }
        }

        /** The database in [file], whichever provider is active. */
        fun get(context: Context, file: String): PlayerDb = synchronized(open) { open.getOrPut(file) { PlayerDb(context.applicationContext, file) } }

        /** Deletes a removed provider's database. */
        fun delete(context: Context, file: String) {
            synchronized(open) { open.remove(file) }?.close()
            if (instance?.fileName == file) instance = null
            context.applicationContext.deleteDatabase(file)
        }

        const val EPG_NAMES_SCHEMA = "(name TEXT PRIMARY KEY,channel TEXT)"
        const val EPG_SCHEMA = "(channel TEXT,start INTEGER,stop INTEGER,title TEXT,description TEXT)"
    }
}

fun <T> Cursor.map(block: (Cursor) -> T): List<T> {
    val result = ArrayList<T>(count)
    while (moveToNext()) result += block(this)
    return result
}
fun Cursor.string(column: Int) = if (isNull(column)) "" else getString(column)
fun Cursor.int(column: Int) = if (isNull(column)) 0 else getInt(column)
private fun Cursor.channel() = Channel(
    string(0), int(1), string(2), string(3), string(4), string(5), int(6),
    int(7) != 0, int(8), favourite = int(10) != 0, adult = int(9) != 0,
)
private fun Cursor.media(table: String) = MediaItem(
    id = string(0), name = string(1), image = string(2), categoryId = string(3),
    extension = if (table == "movies") string(4) else "mp4",
    plot = string(if (table == "movies") 5 else 4), rating = string(if (table == "movies") 6 else 5),
    position = int(if (table == "movies") 7 else 6),
    adult = int(if (table == "movies") 8 else 7) != 0,
)
private fun Cursor.watchState() = WatchState(string(0), string(1), getLong(2), getLong(3), getInt(4) != 0, getLong(5), string(6))
private fun Cursor.programme() = Programme(string(0), getLong(1), getLong(2), EpgTitle.clean(string(3)), string(4))

/** Normalises a channel name for guide matching: "UK | BBC One HD" and "BBC One" both become "bbcone". */
fun epgName(raw: String): String {
    val base = raw.substringAfterLast('|').lowercase()
        .replace(Regex("""\b(hd|fhd|uhd|4k|sd|hevc|h265|raw|backup)\b"""), " ")
    return base.filter { it.isLetterOrDigit() }
}
