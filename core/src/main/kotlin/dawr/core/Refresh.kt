package dawr.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.time.Clock
import java.time.Instant
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** A look for devices: when it started, the ids of the devices that [answered], and one line per problem. */
data class Refresh(val startedAt: Instant, val answered: Set<String>, val warnings: List<String>)

/**
 * Looks for devices and stores what the sources say. One look runs at a time on this machine, so an older answer
 * never replaces a newer one. A caller that waited takes the last result if that look started after it asked.
 */
fun Ledger.refreshDevices(providers: List<DeviceProvider>, clock: Clock): Refresh {
    val asked = clock.instant()
    return RefreshLock.hold(home) { file ->
        val last = read(file)
        if (last != null && last.startedAt > asked && last.startedAt <= clock.instant()) {
            last
        } else {
            val startedAt = clock.instant()
            look(providers, startedAt).also { write(file, it) }
        }
    }
}

private object RefreshLock {
    // A file lock holds other processes back, but not other threads of this one.
    private val threads = ReentrantLock()

    fun <T> hold(home: DawrHome, block: (FileChannel) -> T): T = threads.withLock {
        FileChannel.open(home.root.resolve("refresh.lock"), CREATE, READ, WRITE).use { file -> file.lock().use { block(file) } }
    }
}

@Serializable
private class LastLook(val startedAtMs: Long, val answered: Set<String>, val warnings: List<String>)

/** Null when no look has finished yet, or when the file is damaged. */
private fun read(file: FileChannel): Refresh? {
    val text = Channels.newInputStream(file.position(0)).readAllBytes().decodeToString()
    val last = try {
        Json.decodeFromString<LastLook>(text)
    } catch (_: SerializationException) {
        return null
    }
    return Refresh(Instant.ofEpochMilli(last.startedAtMs), last.answered, last.warnings)
}

private fun write(file: FileChannel, refresh: Refresh) {
    val text = Json.encodeToString(LastLook(refresh.startedAt.toEpochMilli(), refresh.answered, refresh.warnings))
    file.truncate(0).position(0)
    val bytes = ByteBuffer.wrap(text.encodeToByteArray())
    while (bytes.hasRemaining()) file.write(bytes)
}
