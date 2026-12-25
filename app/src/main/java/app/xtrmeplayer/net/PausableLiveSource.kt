package app.xtrmeplayer.net

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** A live MPEG-TS stream that keeps downloading while the player is paused (see [SpillBuffer]), so live TV can be paused. */
@androidx.annotation.OptIn(UnstableApi::class)
class PausableLiveSource(
    private val http: OkHttpClient,
    private val headers: Map<String, String>,
    private val directory: File,
) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var call: Call? = null
    private var buffer: SpillBuffer? = null
    private var spec: DataSpec? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        spec = dataSpec
        val request = Request.Builder().url(dataSpec.uri.toString()).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        val running = http.newCall(request).also { call = it }
        val answer = CompletableFuture<Response>()
        // Not execute(): the player interrupts this thread to give up on a stream, which a blocked connect does not notice.
        running.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { answer.completeExceptionally(e) }
            override fun onResponse(call: Call, response: Response) { if (!answer.complete(response)) response.close() }
        })
        val response = try { answer.get() }
            catch (e: InterruptedException) {
                running.cancel()
                answer.whenComplete { late, _ -> late?.close() }
                Thread.currentThread().interrupt(); throw InterruptedIOException()
            }
            catch (e: ExecutionException) {
                val cause = e.cause as? IOException ?: IOException(e.cause)
                throw HttpDataSource.HttpDataSourceException.createForIOException(cause, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
            }
        if (!response.isSuccessful) {
            val fields = response.headers.toMultimap()
            response.close()
            throw HttpDataSource.InvalidResponseCodeException(response.code, response.message, null, fields, dataSpec, ByteArray(0))
        }
        uri = Uri.parse(response.request.url.toString())
        val room = directory.apply { mkdirs() }.usableSpace / 3
        val queue = SpillBuffer(MEMORY, if (room < 32L * 1024 * 1024) 0L else minOf(DISK, room)) { File.createTempFile("live", ".ts", directory) }
        buffer = queue
        Thread({ pump(response, queue) }, "live-stream").apply { isDaemon = true }.start()
        opened = true
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    private fun pump(response: Response, queue: SpillBuffer) {
        try {
            response.use { r ->
                val input = r.body!!.byteStream()
                val chunk = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    if (n > 0 && !queue.write(chunk, n)) return
                }
            }
            queue.end()
        } catch (e: Exception) { queue.end(e as? IOException ?: IOException(e)) }
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        val n = try { buffer?.read(target, offset, length) ?: -1 }
            catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
            catch (e: IOException) { throw HttpDataSource.HttpDataSourceException.createForIOException(e, spec!!, HttpDataSource.HttpDataSourceException.TYPE_READ) }
        if (n > 0) bytesTransferred(n)
        return if (n < 0) C.RESULT_END_OF_INPUT else n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        call?.cancel(); call = null
        buffer?.close(); buffer = null
        uri = null
        if (opened) { opened = false; transferEnded() }
    }

    companion object {
        private const val MEMORY = 4 * 1024 * 1024
        private const val DISK = 1024L * 1024 * 1024

        fun directory(cache: File) = File(cache, "live")
        /** Files left behind when the app was killed. */
        fun clean(cache: File) { directory(cache).listFiles()?.forEach { it.delete() } }
    }
}
