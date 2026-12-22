package dawr.core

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

/** A look for devices: when it started, and one line per problem. */
data class Refresh(val startedAt: Instant, val warnings: List<String>)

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
            Refresh(startedAt, look(providers, startedAt.epochSecond)).also { write(file, it) }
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

private fun read(file: FileChannel): Refresh? {
    val lines = Channels.newInputStream(file.position(0)).readAllBytes().decodeToString().lines()
    val startedAt = lines.first().toLongOrNull() ?: return null
    return Refresh(Instant.ofEpochMilli(startedAt), lines.drop(1).filter { it.isNotEmpty() })
}

private fun write(file: FileChannel, refresh: Refresh) {
    val text = (listOf(refresh.startedAt.toEpochMilli()) + refresh.warnings).joinToString("\n")
    file.truncate(0).position(0)
    val bytes = ByteBuffer.wrap(text.encodeToByteArray())
    while (bytes.hasRemaining()) file.write(bytes)
}
