package app.xtrmeplayer.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import app.xtrmeplayer.net.XtreamException
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.InputStream
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import java.util.zip.GZIPInputStream

object XmlTvTime {
    fun parse(value: String?): Long? {
        val text = value?.trim().orEmpty()
        if (text.length < 12 || !text.take(12).all(Char::isDigit)) return null
        val padded = text.padEnd(14, '0')
        if (!padded.take(14).all(Char::isDigit)) return null
        return try {
            val calendar = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
                isLenient = false
                clear()
                set(padded.substring(0, 4).toInt(), padded.substring(4, 6).toInt() - 1,
                    padded.substring(6, 8).toInt(), padded.substring(8, 10).toInt(),
                    padded.substring(10, 12).toInt(), padded.substring(12, 14).toInt())
            }
            var time = calendar.timeInMillis
            val rest = text.drop(14).trimStart()
            if (rest.length >= 5 && (rest[0] == '+' || rest[0] == '-') && rest.substring(1, 5).all(Char::isDigit)) {
                val hours = rest.substring(1, 3).toInt()
                val minutes = rest.substring(3, 5).toInt()
                if (hours > 14 || minutes > 59) return null
                val offset = (hours * 60L + minutes) * 60_000L
                time += if (rest[0] == '+') -offset else offset
            }
            time
        } catch (_: IllegalArgumentException) { null }
    }
}

class XmlTvImporter(private val db: PlayerDb) {
    /**
     * Imports the guide into a fresh table, committing in chunks so the database is never locked for the whole import,
     * then swaps it in with one short transaction. With [wantedIds]/[wantedNames] only programmes for channels the user
     * actually has are kept (a provider's guide covers thousands of channels the account does not show).
     */
    fun import(
        source: InputStream, now: Long = System.currentTimeMillis(), onProgress: ((Int) -> Unit)? = null,
        wantedIds: Set<String>? = null, wantedNames: Set<String>? = null,
    ): Int {
        val raw = source.buffered()
        raw.mark(2)
        val first = raw.read(); val second = raw.read(); raw.reset()
        val input = if (first == 0x1f && second == 0x8b) GZIPInputStream(raw) else raw
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, "UTF-8")
        val sqlite = db.writableDatabase
        sqlite.execSQL("DROP TABLE IF EXISTS programmes_new")
        sqlite.execSQL("CREATE TABLE programmes_new${PlayerDb.EPG_SCHEMA}")
        sqlite.execSQL("DROP TABLE IF EXISTS epg_names_new")
        sqlite.execSQL("CREATE TABLE epg_names_new${PlayerDb.EPG_NAMES_SCHEMA}")
        val insert = sqlite.compileStatement("INSERT INTO programmes_new(channel,start,stop,title,description) VALUES (?,?,?,?,?)")
        val nameInsert = sqlite.compileStatement("INSERT OR IGNORE INTO epg_names_new(name,channel) VALUES (?,?)")
        val filtering = wantedIds != null || wantedNames != null
        val accepted = HashSet<String>()
        val horizon = now + 3 * 24 * 60 * 60_000L // programmes that ended before now - KEEP_PAST_MS are dropped (catch-up replays need them)
        var count = 0
        var inBatch = 0
        var open = false
        fun begin() { sqlite.beginTransaction(); open = true }
        fun commit() { sqlite.setTransactionSuccessful(); sqlite.endTransaction(); open = false }
        try {
            begin()
            var channel = ""
            var xmlChannelId = ""
            var start = 0L
            var stop = 0L
            var title = ""
            var description = ""
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "channel" -> {
                            xmlChannelId = (parser.getAttributeValue(null, "id") ?: "").trim().lowercase()
                            if (wantedIds?.contains(xmlChannelId) == true) accepted.add(xmlChannelId)
                        }
                        "display-name" -> if (xmlChannelId.isNotEmpty()) {
                            val key = epgName(parser.nextText())
                            if (key.isNotEmpty()) {
                                if (wantedNames?.contains(key) == true) accepted.add(xmlChannelId)
                                nameInsert.bindString(1, key); nameInsert.bindString(2, xmlChannelId); nameInsert.executeInsert()
                            }
                        }
                        "programme" -> {
                            channel = (parser.getAttributeValue(null, "channel") ?: "").trim().lowercase()
                            start = XmlTvTime.parse(parser.getAttributeValue(null, "start")) ?: 0
                            stop = XmlTvTime.parse(parser.getAttributeValue(null, "stop")) ?: 0
                            title = ""; description = ""
                        }
                        "title" -> if (start != 0L) title = parser.nextText().trim()
                        "desc" -> if (start != 0L) description = parser.nextText().trim()
                    }
                    XmlPullParser.END_TAG -> if (parser.name == "channel") {
                        xmlChannelId = ""
                    } else if (parser.name == "programme") {
                        if (channel.isNotEmpty() && start > 0) {
                            if (stop <= start) stop = start + 30 * 60_000L
                            if (stop >= now - KEEP_PAST_MS && start <= horizon && (!filtering || channel in accepted || wantedIds?.contains(channel) == true)) {
                                insert.bindString(1, channel); insert.bindLong(2, start); insert.bindLong(3, stop)
                                insert.bindString(4, title); insert.bindString(5, description)
                                insert.executeInsert()
                                count++
                                if (++inBatch >= 5000) {
                                    commit(); begin(); inBatch = 0
                                    onProgress?.invoke(count)
                                }
                            }
                        }
                        start = 0
                    }
                }
                event = parser.next()
            }
            if (count == 0) throw XtreamException("The guide file contained no current programmes for your channels")
            commit()
            begin()
            // Most providers' guide files start at "now", so every import would erase the past and catch-up would only reach
            // back to the time of the last update. Keep what already aired (within the archive window) from the old table,
            // for each channel only the part older than anything the new file has.
            sqlite.execSQL(
                "INSERT INTO programmes_new(channel,start,stop,title,description) " +
                    "SELECT p.channel,p.start,p.stop,p.title,p.description FROM programmes p " +
                    "LEFT JOIN (SELECT channel, MIN(start) AS first FROM programmes_new GROUP BY channel) n ON n.channel=p.channel " +
                    "WHERE p.stop>=? AND p.stop<=? AND p.start < COALESCE(n.first, ?)",
                arrayOf(now - KEEP_PAST_MS, now, now),
            )
            sqlite.execSQL("DROP TABLE programmes")
            sqlite.execSQL("ALTER TABLE programmes_new RENAME TO programmes")
            sqlite.execSQL("DROP TABLE epg_names")
            sqlite.execSQL("ALTER TABLE epg_names_new RENAME TO epg_names")
            sqlite.execSQL("CREATE INDEX programmes_lookup ON programmes(channel,start)")
            db.putMeta("epg_sync", System.currentTimeMillis().toString())
            commit()
        } catch (e: XtreamException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e // the update was stopped, the guide is not at fault
        } catch (e: Exception) {
            throw XtreamException("EPG download or parsing failed: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            if (open) sqlite.endTransaction()
            try { insert.close(); nameInsert.close() } catch (_: Exception) {}
            try { input.close() } catch (_: Exception) {}
            try { sqlite.execSQL("DROP TABLE IF EXISTS programmes_new") } catch (_: Exception) {}
            try { sqlite.execSQL("DROP TABLE IF EXISTS epg_names_new") } catch (_: Exception) {}
        }
        return count
    }

    companion object {
        /** How far back the guide is kept: the programmes behind catch-up replays. */
        const val KEEP_PAST_MS = 3 * 24 * 60 * 60_000L
    }
}

private fun InputStream.buffered() = if (this is BufferedInputStream) this else BufferedInputStream(this, 256 * 1024)
