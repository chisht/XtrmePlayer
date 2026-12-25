package app.xtrmeplayer.net

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.test.core.app.ApplicationProvider
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Random
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PausableLiveTest {
    private val directory = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "live").apply { mkdirs() }
    private fun file() = File.createTempFile("test", ".ts", directory)
    private fun drain(b: SpillBuffer, step: Int): ByteArray {
        val out = ByteArrayOutputStream(); val chunk = ByteArray(step)
        while (true) { val n = b.read(chunk, 0, step); if (n < 0) break; out.write(chunk, 0, n) }
        return out.toByteArray()
    }

    @Test fun everythingComesOutInOrderThroughMemoryAndDisk() {
        val data = ByteArray(300_000).also { Random(1).nextBytes(it) }
        val b = SpillBuffer(10_000, 50_000, ::file) // the ring wraps several times
        val writer = thread {
            val random = Random(2); var at = 0
            while (at < data.size) { val n = minOf(1 + random.nextInt(4000), data.size - at); b.write(data.copyOfRange(at, at + n), n); at += n }
            b.end()
        }
        // "Paused": memory and disk fill, and then the writer waits.
        val end = System.nanoTime() + 10_000_000_000
        while (writer.state != Thread.State.WAITING && System.nanoTime() < end) Thread.sleep(5)
        assertTrue("held ${b.size}", b.size in 42_000..60_000)
        assertArrayEquals(data, drain(b, 3000))
        writer.join()
        b.close()
        assertEquals(0, directory.listFiles()!!.size)
    }

    @Test fun nothingIsWrittenToDiskWhileThePlayerKeepsUp() {
        var files = 0
        val b = SpillBuffer(10_000, 50_000) { files++; file() }
        val chunk = ByteArray(5000)
        repeat(100) { b.write(chunk, chunk.size); assertEquals(5000, b.read(ByteArray(5000), 0, 5000)) }
        assertEquals(0, files)
    }

    @Test fun anErrorComesAfterWhatWasReceived() {
        val b = SpillBuffer(100, 0, ::file)
        b.write(byteArrayOf(1, 2), 2); b.end(IOException("gone"))
        assertEquals(2, b.read(ByteArray(10), 0, 10))
        try { b.read(ByteArray(10), 0, 10); fail() } catch (e: IOException) { assertEquals("gone", e.message) }
    }

    @Test fun closingFreesAWaitingWriter() {
        val b = SpillBuffer(10, 0, ::file)
        b.write(ByteArray(10), 10)
        var result = true
        val writer = thread { result = b.write(ByteArray(10), 10) }
        Thread.sleep(50); b.close(); writer.join(2000)
        assertFalse(writer.isAlive); assertFalse(result)
    }

    @Test fun readsALiveStreamWithItsHeaders() {
        val server = MockWebServer().apply { start() }
        val data = ByteArray(200_000).also { Random(3).nextBytes(it) }
        server.enqueue(MockResponse().setChunkedBody(Buffer().write(data), 8000))
        val source = PausableLiveSource(OkHttpClient(), mapOf("Referer" to "http://site.example/"), directory)
        assertEquals(C.LENGTH_UNSET.toLong(), source.open(DataSpec(Uri.parse(server.url("/live/1.ts").toString()))))
        val out = ByteArrayOutputStream(); val chunk = ByteArray(7000)
        while (true) { val n = source.read(chunk, 0, chunk.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(chunk, 0, n) }
        source.close()
        assertArrayEquals(data, out.toByteArray())
        assertEquals("http://site.example/", server.takeRequest().getHeader("Referer"))
        server.enqueue(MockResponse().setResponseCode(404))
        try { source.open(DataSpec(Uri.parse(server.url("/live/2.ts").toString()))); fail() }
        catch (e: HttpDataSource.InvalidResponseCodeException) { assertEquals(404, e.responseCode) }
        source.close()
        server.shutdown()
    }
}
