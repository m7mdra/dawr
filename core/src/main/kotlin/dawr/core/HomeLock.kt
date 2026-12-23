package dawr.core

import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** A lock between all processes that use the same ledger. Its [file] is in the folder of the ledger. */
internal class HomeLock(private val file: String) {
    // A file lock holds other processes back, but not other threads of this one.
    private val threads = ReentrantLock()

    val isHeldByThisThread get() = threads.isHeldByCurrentThread

    /** Runs [block] with the open file. Runs [blocked] instead when someone else holds the lock for longer than [patience]. */
    fun <T> hold(home: DawrHome, patience: Duration, blocked: () -> T, block: (FileChannel) -> T): T {
        val deadline = System.nanoTime() + patience.toNanos()
        if (!threads.tryLock(patience.toNanos(), TimeUnit.NANOSECONDS)) return blocked()
        try {
            return FileChannel.open(home.root.resolve(file), CREATE, READ, WRITE).use { channel ->
                val lock = lock(channel, deadline) ?: return blocked()
                lock.use { block(channel) }
            }
        } finally {
            threads.unlock()
        }
    }

    private fun lock(channel: FileChannel, deadline: Long): FileLock? {
        while (true) {
            channel.tryLock()?.let { return it }
            if (System.nanoTime() > deadline) return null
            Thread.sleep(RETRY_MS)
        }
    }

    private companion object {
        const val RETRY_MS = 20L
    }
}
