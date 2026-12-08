package app.fitsmate.core.stack

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * A frame's planes between stacking passes: kept in memory while there is room, otherwise in a
 * file in the work folder. Memory first means a PC with plenty of RAM never waits on its disk
 * (or on a virus scanner checking every new temp file).
 */
internal class Spill private constructor(
    private val store: SpillStore,
    private var planes: List<FloatArray>?,
    private val file: File?,
    val channels: Int,
    /** Floats per plane. */
    val size: Int,
) {
    private var raf: RandomAccessFile? = null

    val inMemory: Boolean get() = planes != null

    /** Every plane. In memory, the stored arrays themselves: callers that change them must copy first. */
    fun read(): List<FloatArray> = planes ?: readFile()

    /** A private copy of every plane, safe to change. */
    fun copy(): List<FloatArray> = planes?.map { it.copyOf() } ?: readFile()

    /** [count] floats of plane [c] from [offset], as a buffer to read with get(i). */
    @Synchronized
    fun range(c: Int, offset: Int, count: Int): FloatBuffer {
        planes?.let { return FloatBuffer.wrap(it[c], offset, count).slice() }
        val f = raf ?: RandomAccessFile(file!!, "r").also { raf = it }
        val bytes = ByteArray(count * 4)
        f.seek((c.toLong() * size + offset) * 4)
        f.readFully(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    }

    /** Frees the memory or deletes the file. */
    @Synchronized
    fun release() {
        if (planes != null) { planes = null; store.give(channels.toLong() * size * 4) }
        raf?.close(); raf = null
        file?.delete()
    }

    private fun readFile(): List<FloatArray> {
        val bytes = ByteArray(size * 4)
        return file!!.inputStream().buffered(1 shl 16).use { input ->
            List(channels) {
                var off = 0
                while (off < bytes.size) { val r = input.read(bytes, off, bytes.size - off); if (r < 0) throw IOException("short file"); off += r }
                FloatArray(size).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
            }
        }
    }

    companion object {
        fun create(store: SpillStore, name: String, planes: List<FloatArray>): Spill {
            val size = planes[0].size
            val bytes = planes.size.toLong() * size * 4
            if (store.take(bytes)) return Spill(store, planes, null, planes.size, size)
            val file = File(store.dir, "$name.f32")
            file.outputStream().buffered(1 shl 16).use { out ->
                val bb = ByteBuffer.allocate(size * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (p in planes) { bb.clear(); bb.asFloatBuffer().put(p); out.write(bb.array()) }
            }
            return Spill(store, null, file, planes.size, size)
        }
    }
}

/** How much frame data may stay in memory; the rest goes to files in [dir]. */
internal class SpillStore(val dir: File, budgetBytes: Long) {
    private val left = AtomicLong(budgetBytes)
    private val used = AtomicLong()
    private val spilled = AtomicInteger()

    fun take(bytes: Long): Boolean {
        while (true) {
            val l = left.get()
            if (l < bytes) { spilled.incrementAndGet(); return false }
            if (left.compareAndSet(l, l - bytes)) { used.addAndGet(bytes); return true }
        }
    }

    fun give(bytes: Long) { left.addAndGet(bytes); used.addAndGet(-bytes) }

    /** Frames that had to go to disk so far. */
    val toDisk: Int get() = spilled.get()

    companion object {
        /**
         * Up to 30 % of the heap for frames, and never more than 6 GB, leaving the rest for the
         * combine strips and work. Past that, subs go to the work folder, which is only a little slower.
         */
        fun defaultBudget(): Long = minOf((Runtime.getRuntime().maxMemory() * 0.3).toLong(), 6L shl 30)
    }
}

/**
 * Runs [work] on every item using [threads] threads and returns the results in input order.
 * [isCancelled] is checked before each item; the first failure stops the rest and is rethrown.
 */
internal fun <T, R> parallelMap(items: List<T>, threads: Int, isCancelled: () -> Boolean = { false }, work: (Int, T) -> R): List<R> {
    if (threads <= 1 || items.size <= 1) return items.mapIndexed { i, t -> if (isCancelled()) throw InterruptedException("Stacking cancelled"); work(i, t) }
    val counter = AtomicInteger()
    val pool = Executors.newFixedThreadPool(threads) { r -> Thread(r, "fitsmate-stack-${counter.incrementAndGet()}").apply { isDaemon = true } }
    try {
        val futures = items.mapIndexed { i, t ->
            pool.submit(Callable { if (isCancelled()) throw InterruptedException("Stacking cancelled"); work(i, t) })
        }
        return futures.map { f ->
            try { f.get() } catch (e: ExecutionException) {
                pool.shutdownNow()
                throw e.cause ?: e
            }
        }
    } finally {
        pool.shutdownNow()
    }
}
