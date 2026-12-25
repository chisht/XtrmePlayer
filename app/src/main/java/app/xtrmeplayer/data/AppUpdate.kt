package app.xtrmeplayer.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

data class Release(val code: Long, val name: String, val sha256: String)

/** Looks for a newer build on the project's release page. Only when asked to: the app never checks by itself. */
object AppUpdate {
    private const val BASE = "https://github.com/chisht/xtrmeplayer/releases/download/latest/"

    fun parse(text: String): Release? = try {
        val o = JSONObject(text)
        Release(o.getLong("versionCode"), o.getString("versionName"), o.getString("sha256").lowercase()).takeIf { it.sha256.length == 64 }
    } catch (_: Exception) { null }

    fun installedCode(context: Context): Long =
        androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    /** The published build. Call off the main thread. */
    fun latest(http: OkHttpClient): Release = http.newCall(Request.Builder().url(BASE + "version.json").build()).execute().use { r ->
        if (r.code == 404) throw IOException("The published build does not say which version it is yet")
        if (!r.isSuccessful) throw IOException("The release page returned HTTP ${r.code}")
        parse(r.body!!.string()) ?: throw IOException("The release page could not be read")
    }

    /** Downloads the build and checks it arrived intact. Android itself refuses one signed with another key. */
    fun download(context: Context, http: OkHttpClient, release: Release, progress: (Int) -> Unit): File {
        val file = File(File(context.cacheDir, "update").apply { mkdirs() }, "XtrmePlayer.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(BASE + "XtrmePlayer.apk").build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("The download returned HTTP ${r.code}")
            val body = r.body!!
            val total = body.contentLength()
            var done = 0L
            var shown = -1
            body.byteStream().use { input -> file.outputStream().use { output ->
                val chunk = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    output.write(chunk, 0, n); digest.update(chunk, 0, n)
                    done += n
                    val percent = if (total > 0) (done * 100 / total).toInt() else 0
                    if (percent != shown) { shown = percent; progress(percent) }
                }
            } }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != release.sha256) {
            file.delete(); throw IOException("The download is damaged. Try again.")
        }
        return file
    }

    fun installIntent(context: Context, file: File): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(FileProvider.getUriForFile(context, context.packageName + ".files", file), "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
}
