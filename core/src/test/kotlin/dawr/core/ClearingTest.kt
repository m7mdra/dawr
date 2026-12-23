package dawr.core

import dawr.core.discovery.ToolFailedException
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import org.junit.jupiter.api.io.TempDir

class ClearingTest {
    @TempDir
    lateinit var temp: Path

    private val cleared = mutableListOf<Long>()
    private var clear: (Device) -> List<String> = { listOf("monkey") }
    private val phones = object : DeviceProvider {
        override val name = "adb"
        override val kinds = setOf(DeviceKind.ANDROID_REAL)
        override fun isAvailable() = true
        override fun discover() = Discovery(emptyList())
        override fun clear(device: Device, since: Instant): List<String> {
            cleared += since.epochSecond
            return clear(device)
        }
    }

    private fun open() = Ledger.open(DawrHome(temp), listOf(phones))

    private fun withLedger(block: (Ledger) -> Unit) = open().use { ledger ->
        ledger.write { it.execute("INSERT INTO devices(id, kind, native_id, name, state, last_seen) VALUES ('android:P', 'android_real', 'SERIAL', 'P', 'online', 1)") }
        block(ledger)
    }

    private fun Ledger.newLease(now: Long = 100) =
        assertIs<ClaimResult.Granted>(claim(ClaimRequest(Want(), "a", null, 60), setOf("android:P"), now)).key

    /** Its process is long gone, and this one watches it. */
    private fun Ledger.run(key: HolderKey, now: Long) = startCommand(key, "test", now) { ProcessRef(999_999, System.currentTimeMillis()) }

    /** Its `dawr exec` was killed. */
    private fun Ledger.abandon(command: RunningCommand) = write { it.execute("UPDATE execs SET exec_pid = 999998 WHERE id = ?", command.id) }

    private fun Ledger.lastEvents(count: Int) = status(100).events.take(count).reversed().map { listOfNotNull(it.type, it.detail).joinToString(": ") }

    private fun Ledger.lease(id: Long) = status().leases.firstOrNull { it.id == id }

    @Test
    fun `a revoked lease ends after everything that its commands left on the device`() = withLedger { ledger ->
        val key = ledger.newLease()
        ledger.endCommand(ledger.run(key, now = 110), "exit 0", now = 120)
        val command = ledger.run(key, now = 130)
        ledger.revoke(key.id, null, now = 140)
        assertEquals(emptyList(), cleared)

        ledger.endCommand(command, "stopped: revoked", now = 141, stopped = true)

        assertEquals(listOf(110L), cleared)
        assertEquals(listOf("ending: revoked", "cleared: monkey", "exec_ended: stopped: revoked", "revoked"), ledger.lastEvents(4))
    }

    @Test
    fun `a stopped command takes only what came after it when the lease goes on`() = withLedger { ledger ->
        val key = ledger.newLease()
        ledger.endCommand(ledger.run(key, now = 110), "exit 0", now = 120)

        ledger.endCommand(ledger.run(key, now = 130), "stopped after 10s (--max)", now = 140, stopped = true)

        assertEquals(listOf(130L), cleared)
        assertEquals(false, ledger.lease(key.id)?.running)
    }

    @Test
    fun `what a command left behind when it ended stays until the lease ends`() {
        val ends = listOf<(Ledger, HolderKey) -> Unit>(
            { ledger, key -> ledger.release(key, now = 125) },
            { ledger, key -> ledger.releaseAsPerson(key.id, now = 125) },
            { ledger, key -> ledger.revoke(key.id, null, now = 125) },
            { ledger, key -> ledger.takeOver(key.id, "me", null, setOf("android:P"), now = 125) },
            { ledger, _ -> ledger.reap(now = 5_000) },
        )
        withLedger { ledger ->
            ends.forEachIndexed { index, end ->
                val key = ledger.newLease()
                ledger.endCommand(ledger.run(key, now = 110), "exit 0", now = 120)
                assertEquals(index, cleared.size)

                end(ledger, key)

                assertEquals(index + 1, cleared.size)
                assertNull(ledger.lease(key.id))
                ledger.status().leases.forEach { ledger.releaseAsPerson(it.id, now = 126) }
            }
        }
        assertEquals(setOf(110L), cleared.toSet())
    }

    @Test
    fun `the last command of a lease clears for all of them`() = withLedger { ledger ->
        val key = ledger.newLease()
        val first = ledger.run(key, now = 110)
        val second = ledger.run(key, now = 120)
        ledger.endCommand(ledger.run(key, now = 125), "stopped after 1s (--max)", now = 126, stopped = true)
        ledger.revoke(key.id, null, now = 130)

        ledger.endCommand(first, "stopped: revoked", now = 131, stopped = true)
        assertEquals(emptyList(), cleared)
        ledger.endCommand(second, "stopped: revoked", now = 131, stopped = true)

        assertEquals(listOf(110L), cleared)
        assertNull(ledger.lease(key.id))
    }

    @Test
    fun `a command that finishes on a released lease clears as well`() = withLedger { ledger ->
        val key = ledger.newLease()
        val command = ledger.run(key, now = 110)
        ledger.release(key, now = 115)
        assertEquals(emptyList(), cleared)

        ledger.endCommand(command, "exit 0", now = 120)

        assertEquals(listOf(110L), cleared)
    }

    @Test
    fun `what a dead dawr exec left ends too`() = withLedger { ledger ->
        val key = ledger.newLease()
        ledger.abandon(ledger.run(key, now = 110))

        ledger.reap(now = 120)

        assertEquals(listOf(110L), cleared)
        assertEquals(listOf("cleared: monkey", "exec_ended: its `dawr exec` died"), ledger.lastEvents(2))
        ledger.reap(now = 121)
        assertEquals(1, cleared.size)
    }

    @Test
    fun `a command that someone else has already closed clears nothing`() = withLedger { ledger ->
        val key = ledger.newLease()
        val command = ledger.run(key, now = 110)
        ledger.endCommand(command, "exit 0", now = 120)

        ledger.endCommand(command, "its `dawr exec` died", now = 121, stopped = true)

        assertEquals(emptyList(), cleared)
    }

    @Test
    fun `a device that does not answer keeps nobody waiting`() = withLedger { ledger ->
        clear = { throw ToolFailedException("it does not answer") }
        val key = ledger.newLease()
        ledger.endCommand(ledger.run(key, now = 110), "exit 0", now = 120)

        ledger.release(key, now = 125)

        assertNull(ledger.lease(key.id))
        assertEquals(listOf("not_cleared: it does not answer", "released"), ledger.lastEvents(2))
    }

    @Test
    fun `nothing is cleared without a command, for someone else, or on a device that is off`() = withLedger { ledger ->
        ledger.release(ledger.newLease(), now = 101)
        val key = ledger.newLease()
        ledger.endCommand(ledger.run(key, now = 110), "exit 0", now = 120)
        assertFailsWith<NotHolderException> { ledger.release(HolderKey(key.id, "wrong234"), now = 121) }
        ledger.write { it.execute("UPDATE devices SET state = 'shutdown'") }

        ledger.release(key, now = 122)

        assertEquals(emptyList(), cleared)
    }

    @Test
    fun `a slow dawr does not clear the device of the next holder`() = withLedger { ledger ->
        val key = ledger.newLease()
        ledger.endCommand(ledger.run(key, now = 110), "exit 0", now = 120)
        val inside = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        clear = { inside.countDown(); goOn.await(10, TimeUnit.SECONDS); emptyList() }

        val slow = thread { open().use { it.reap(now = 5_000) } }
        inside.await(10, TimeUnit.SECONDS)
        val other = thread { open().use { it.reap(now = 5_000) } }
        Thread.sleep(200)
        assertEquals(1, ledger.status().leases.size)
        goOn.countDown()
        listOf(slow, other).forEach { it.join() }

        assertEquals(1, cleared.size)
        assertEquals(emptyList(), ledger.status().leases)
    }
}
