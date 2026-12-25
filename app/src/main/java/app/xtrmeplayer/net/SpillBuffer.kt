package app.xtrmeplayer.net

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * A first-in, first-out byte buffer between a live stream and the player. While the player keeps up, everything stays in
 * a little memory. When it stops reading (live TV is paused) the rest goes to a file used as a ring, so the stream keeps
 * arriving and carries on from where it was paused. When the file is full the writer waits.
 */
class SpillBuffer(private val memoryLimit: Int, private val diskLimit: Long, private val newFile: () -> File) {
    private val lock = Object()
    private val memory = ArrayDeque<ByteArray>()
    private var headOffset = 0
    private var memoryBytes = 0
    private var file: File? = null
    private var disk: RandomAccessFile? = null
    private var readAt = 0L
    private var writeAt = 0L
    private var diskBytes = 0L
    private var ended = false
    private var failure: IOException? = null
    private var closed = false

    /** Bytes waiting to be read. */
    val size: Long get() = synchronized(lock) { memoryBytes + diskBytes }

    /** Adds [length] bytes, waiting for room if there is none. False once the buffer is closed. */
    fun write(source: ByteArray, length: Int): Boolean = synchronized(lock) {
        // What is on disk is newer than what is in memory, so nothing may go to memory until the disk part has been read.
        while (!closed) {
            if (diskBytes == 0L && (memoryBytes == 0 || memoryBytes + length <= memoryLimit)) {
                memory.addLast(source.copyOf(length)); memoryBytes += length
                lock.notifyAll(); return true
            }
            if (diskBytes + length <= diskLimit) { spill(source, length); lock.notifyAll(); return true }
            lock.wait()
        }
        false
    }

    private fun spill(source: ByteArray, length: Int) {
        val out = disk ?: RandomAccessFile(newFile().also { file = it }, "rw").also { disk = it }
        var from = 0
        while (from < length) {
            val part = minOf((length - from).toLong(), diskLimit - writeAt).toInt()
            out.seek(writeAt); out.write(source, from, part)
            from += part
            writeAt = (writeAt + part) % diskLimit
        }
        diskBytes += length
    }

    /** Reads up to [length] bytes, waiting for some; -1 at the end of the stream. Throws what the stream failed with, once everything before it was read. */
    fun read(target: ByteArray, offset: Int, length: Int): Int = synchronized(lock) {
        if (length == 0) return 0
        while (true) {
            if (closed) return -1
            if (memoryBytes > 0) {
                val head = memory.first()
                val n = minOf(length, head.size - headOffset)
                System.arraycopy(head, headOffset, target, offset, n)
                headOffset += n; memoryBytes -= n
                if (headOffset == head.size) { memory.removeFirst(); headOffset = 0 }
                lock.notifyAll(); return n
            }
            if (diskBytes > 0) {
                val n = minOf(length.toLong(), diskBytes, diskLimit - readAt).toInt()
                val input = disk!!
                input.seek(readAt); input.readFully(target, offset, n)
                readAt = (readAt + n) % diskLimit
                diskBytes -= n
                lock.notifyAll(); return n
            }
            failure?.let { throw it }
            if (ended) return -1
            lock.wait()
        }
        @Suppress("UNREACHABLE_CODE") -1
    }

    /** The stream is over: normally, or with an error. What was buffered can still be read. */
    fun end(error: IOException? = null) = synchronized(lock) { ended = true; failure = error; lock.notifyAll() }

    fun close() = synchronized(lock) {
        closed = true
        memory.clear(); memoryBytes = 0; diskBytes = 0
        try { disk?.close() } catch (_: IOException) {}
        file?.delete()
        disk = null; file = null
        lock.notifyAll()
    }
}
