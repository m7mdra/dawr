package dawr.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * A look for devices: when it started, the ids of the devices that [answered], one line per problem, and the names of
 * the sources that were [missing] in the process that looked.
 */
data class Refresh(val startedAt: Instant, val answered: Set<String>, val warnings: List<String>, val missing: Set<String>)

class LookBlockedException(patience: Duration) :
    Exception("Another dawr process has been looking for devices for over ${patience.toSeconds()}s. If it hangs, stop it and try again.")

/**
 * Looks for devices and stores what the sources say. One look runs at a time on this machine, so an older answer
 * never replaces a newer one. A caller that waited takes the last result if that look started after it asked.
 * The caller waits for other looks no longer than [patience]. [onLook] runs when the caller has to look itself.
 */
fun Ledger.refreshDevices(
    providers: List<DeviceProvider>,
    clock: Clock,
    patience: Duration = Duration.ofSeconds(60),
    onLook: () -> Unit = {},
): Refresh {
    val asked = clock.instant()
    return RefreshLock.hold(home, patience) { file ->
        val last = read(file)
        if (last != null && last.startedAt > asked && last.startedAt <= clock.instant() && last.hadEverySource(providers)) {
            last
        } else {
            onLook()
            val startedAt = clock.instant()
            look(providers, startedAt).also { write(file, it) }
        }
    }
}

private object RefreshLock {
    // A file lock holds other processes back, but not other threads of this one.
    private val threads = ReentrantLock()

    fun <T> hold(home: DawrHome, patience: Duration, block: (FileChannel) -> T): T {
        val deadline = System.nanoTime() + patience.toNanos()
        if (!threads.tryLock(patience.toNanos(), TimeUnit.NANOSECONDS)) throw LookBlockedException(patience)
        try {
            return FileChannel.open(home.root.resolve("refresh.lock"), CREATE, READ, WRITE).use { file ->
                val lock = lock(file, deadline) ?: throw LookBlockedException(patience)
                lock.use { block(file) }
            }
        } finally {
            threads.unlock()
        }
    }

    private fun lock(file: FileChannel, deadline: Long): FileLock? {
        while (true) {
            file.tryLock()?.let { return it }
            if (System.nanoTime() > deadline) return null
            Thread.sleep(RETRY_MS)
        }
    }

    private const val RETRY_MS = 20L
}

/** Another process can have a different PATH, and so lack a tool that this one has. */
private fun Refresh.hadEverySource(providers: List<DeviceProvider>) =
    providers.none { it.name in missing && runCatching(it::isAvailable).getOrDefault(true) }

@Serializable
private class LastLook(val startedAtMs: Long, val answered: Set<String>, val warnings: List<String>, val missing: Set<String>)

/** Null when no look has finished yet, or when the file is damaged. */
private fun read(file: FileChannel): Refresh? {
    val text = Channels.newInputStream(file.position(0)).readAllBytes().decodeToString()
    val last = try {
        Json.decodeFromString<LastLook>(text)
    } catch (_: SerializationException) {
        return null
    }
    return Refresh(Instant.ofEpochMilli(last.startedAtMs), last.answered, last.warnings, last.missing)
}

private fun write(file: FileChannel, refresh: Refresh) {
    val text = Json.encodeToString(LastLook(refresh.startedAt.toEpochMilli(), refresh.answered, refresh.warnings, refresh.missing))
    file.truncate(0).position(0)
    val bytes = ByteBuffer.wrap(text.encodeToByteArray())
    while (bytes.hasRemaining()) file.write(bytes)
}
