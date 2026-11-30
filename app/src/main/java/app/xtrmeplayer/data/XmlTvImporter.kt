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
    fun import(source: InputStream, now: Long = System.currentTimeMillis(), onProgress: ((Int) -> Unit)? = null): Int {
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
        var count = 0
        sqlite.beginTransaction()
        try {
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
                        "channel" -> xmlChannelId = (parser.getAttributeValue(null, "id") ?: "").trim().lowercase()
                        "display-name" -> if (xmlChannelId.isNotEmpty()) {
                            val key = epgName(parser.nextText())
                            if (key.isNotEmpty()) sqlite.insertWithOnConflict("epg_names_new", null, ContentValues().apply {
                                put("name", key); put("channel", xmlChannelId)
                            }, SQLiteDatabase.CONFLICT_IGNORE)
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
                            if (stop >= now - 24 * 60 * 60_000L) {
                                sqlite.insert("programmes_new", null, ContentValues().apply {
                                    put("channel", channel); put("start", start); put("stop", stop)
                                    put("title", title); put("description", description)
                                })
                                count++
                                if (count % 5000 == 0) onProgress?.invoke(count)
                            }
                        }
                        start = 0
                        if (count % 1000 == 0) sqlite.yieldIfContendedSafely()
                    }
                }
                event = parser.next()
            }
            if (count == 0) throw XtreamException("The guide file contained no current programmes")
            sqlite.execSQL("DROP TABLE programmes")
            sqlite.execSQL("ALTER TABLE programmes_new RENAME TO programmes")
            sqlite.execSQL("DROP TABLE epg_names")
            sqlite.execSQL("ALTER TABLE epg_names_new RENAME TO epg_names")
            sqlite.execSQL("CREATE INDEX programmes_lookup ON programmes(channel,start)")
            db.putMeta("epg_sync", System.currentTimeMillis().toString())
            sqlite.setTransactionSuccessful()
        } catch (e: XtreamException) {
            throw e
        } catch (e: Exception) {
            throw XtreamException("EPG download or parsing failed: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            sqlite.endTransaction()
            try { input.close() } catch (_: Exception) {}
            if (count == 0) {
                try { sqlite.execSQL("DROP TABLE IF EXISTS programmes_new") } catch (_: Exception) {}
            }
            try { sqlite.execSQL("DROP TABLE IF EXISTS epg_names_new") } catch (_: Exception) {}
        }
        return count
    }
}

private fun InputStream.buffered() = if (this is BufferedInputStream) this else BufferedInputStream(this, 256 * 1024)
