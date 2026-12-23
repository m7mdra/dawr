package dawr.core

import dawr.core.discovery.ToolFailedException
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class ClearingTest {
    @TempDir
    lateinit var temp: Path

    private val cleared = CopyOnWriteArrayList<Long>()
    private val clearedDevices = CopyOnWriteArrayList<String>()
    private var clear: (Device) -> List<String> = { listOf("monkey") }
    private val phones = object : DeviceProvider {
        override val name = "adb"
        override val kinds = setOf(DeviceKind.ANDROID_REAL)
        override fun isAvailable() = true
        override fun discover() = Discovery(emptyList())
        override fun clear(device: Device, since: Instant): List<String> {
            cleared += since.epochSecond
            clearedDevices += device.name
            return clear(device)
        }
    }

    private fun open() = Ledger.open(DawrHome(temp), listOf(phones))

    private fun withLedger(block: (Ledger) -> Unit) = open().use { ledger ->
        listOf("P", "Q").forEach { name ->
            ledger.write { it.execute("INSERT INTO devices(id, kind, native_id, name, state, last_seen) VALUES ('android:$name', 'android_real', 'SERIAL', '$name', 'online', 1)") }
        }
        block(ledger)
    }

    private fun Ledger.newLease(now: Long = 100, device: String = "P") =
        assertIs<ClaimResult.Granted>(claim(ClaimRequest(Want(device = "android:$device"), "a", null, 60), setOf("android:P", "android:Q"), now)).key

    /** A lease that only has to be cleared. */
    private fun Ledger.usedLease(device: String = "P") = newLease(device = device).also { endCommand(run(it, now = 110), "exit 0", now = 120) }

    /** Runs [block] while another process clears P for a lease that has expired. */
    private fun whileClearingP(block: () -> Unit) {
        val inside = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        clear = { device ->
            if (device.name == "P") {
                inside.countDown()
                goOn.await(30, TimeUnit.SECONDS)
            }
            listOf("monkey")
        }
        val slow = thread { open().use { it.reap(now = 5_000) } }
        try {
            check(inside.await(10, TimeUnit.SECONDS)) { "P was not cleared" }
            block()
        } finally {
            goOn.countDown()
            slow.join()
        }
    }

    private fun <T> quickly(block: () -> T): T {
        val start = System.nanoTime()
        return block().also { assertTrue(System.nanoTime() - start < 2_000_000_000, "took ${(System.nanoTime() - start) / 1_000_000} ms") }
    }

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
        assertEquals(listOf("ending: revoked", "exec_ended: stopped: revoked (11s) test", "cleared: monkey", "revoked"), ledger.lastEvents(4))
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
        assertEquals(listOf("cleared: monkey", "exec_ended: its `dawr exec` died (10s) test"), ledger.lastEvents(2))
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
    fun `a device that hangs does not hold up a takeover of another one`() = withLedger { ledger ->
        ledger.usedLease("P")
        val key = ledger.newLease(now = 130, device = "Q")
        val command = ledger.run(key, now = 130)

        whileClearingP {
            quickly { ledger.takeOver(key.id, "me", null, setOf("android:Q"), now = 5_001) }

            assertEquals("taken_over", ledger.lossOf(command))
            quickly { ledger.endCommand(command, "stopped: taken_over", now = 5_002, stopped = true) }
            assertNull(ledger.lease(key.id))
        }
        assertEquals(listOf("P", "Q"), clearedDevices)
    }

    @Test
    fun `an action of a person reaches the command before anything is cleared`() = withLedger { ledger ->
        ledger.usedLease("P")
        val actions = listOf<(Long) -> Unit>({ ledger.takeOver(it, "me", null, emptySet(), 5_001) }, { ledger.revoke(it, null, 5_001) }, { ledger.releaseAsPerson(it, 5_001) })
        actions.forEach { action ->
            val key = open().use { it.newLeaseWithoutReaping("Q") }

            action(key)

            assertEquals(true, ledger.lease(key)?.ending)
            ledger.write { it.execute("UPDATE leases SET ended_at = 1 WHERE id = ?", key) }
        }
        assertEquals(emptyList(), clearedDevices)
    }

    private fun Ledger.newLeaseWithoutReaping(device: String): Long = write { db ->
        val id = db.query("INSERT INTO leases(device_id, owner, owner_kind, granted_at, confirmed_at, last_activity, token_hash) VALUES ('android:$device', 'a', 'agent', 5000, 5000, 5000, 'x') RETURNING id") { it.getLong("id") }.single()
        val pid = ProcessHandle.current().pid()
        db.execute("INSERT INTO execs(lease_id, exec_pid, child_pid, child_start, started_at) VALUES (?, ?, 999999, ?, 5000)", id, pid, System.currentTimeMillis())
        id
    }

    @Test
    fun `nobody ends a lease while its device is being cleared, and the others go on`() = withLedger { ledger ->
        val p = ledger.usedLease("P")
        val q = ledger.usedLease("Q")

        whileClearingP {
            quickly { ledger.reap(now = 5_001) }

            assertEquals(true, ledger.lease(p.id)?.ending)
            assertNull(ledger.lease(q.id))
            ledger.run(ledger.newLease(now = 5_002, device = "Q"), now = 5_002)
            assertIs<ClaimResult.Busy>(ledger.claim(ClaimRequest(Want(device = "android:P"), "b", null, 60), setOf("android:P"), 5_002))
        }

        assertNull(ledger.lease(p.id))
        assertEquals(listOf("P", "Q"), clearedDevices)
        assertEquals(1, ledger.status().leases.size)
    }

    @Test
    fun `a command does not start while its device is being cleared`() = withLedger { ledger ->
        val key = ledger.newLease()
        val first = ledger.run(key, now = 110)
        val inside = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        clear = { inside.countDown(); goOn.await(30, TimeUnit.SECONDS); listOf("monkey") }
        val stopping = thread { open().use { it.endCommand(first, "stopped after 1s (--max)", now = 111, stopped = true) } }
        inside.await(10, TimeUnit.SECONDS)
        var started = false
        val starting = thread { open().use { it.startCommand(key, "next", 112) { started = true; ProcessRef(999_999, System.currentTimeMillis()) } } }

        Thread.sleep(300)
        assertEquals(false, started)
        goOn.countDown()
        listOf(stopping, starting).forEach { it.join() }

        assertEquals(true, started)
        assertEquals(1, cleared.size)
    }

    @Test
    fun `a lease whose dawr died while it cleared the device is ended by the next one`() = withLedger { ledger ->
        val key = ledger.usedLease()
        ledger.write { it.execute("UPDATE leases SET ending_at = 130, end_reason = 'revoked' WHERE id = ?", key.id) }

        ledger.reap(now = 131)

        assertEquals(listOf(110L), cleared)
        assertEquals(listOf("cleared: monkey", "revoked"), ledger.lastEvents(2))
        assertNull(ledger.lease(key.id))
    }
}
