package dawr.core

import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

@DisabledOnOs(OS.WINDOWS)
class ExecTest {
    @TempDir
    lateinit var temp: Path

    private val processes = processControl()
    private val started = mutableListOf<ProcessRef>()
    private val me = ProcessHandle.current().pid()

    private fun withLedger(block: (Ledger) -> Unit) = Ledger.open(DawrHome(temp)).use { ledger ->
        ledger.write { it.execute("INSERT INTO devices(id, kind, native_id, name, state, last_seen) VALUES ('android:P', 'android_real', 'SERIAL', 'P', 'online', 1)") }
        block(ledger)
    }

    private fun sleep() = processes.start(listOf("sleep", "50"), System.getenv()).also { started += it }

    @AfterEach
    fun stopAll() = started.forEach { processes.stop(it, Duration.ofSeconds(2)) }

    private fun Ledger.request(idle: Long = 60, queue: Boolean = false, now: Long = 100) =
        claim(ClaimRequest(Want(), "a", null, idle), setOf("android:P"), now, queue)

    private fun Ledger.newLease(idle: Long = 60) = assertIs<ClaimResult.Granted>(request(idle)).key

    private fun Ledger.run(key: HolderKey, now: Long = 100, line: String = "sleep 50") = startCommand(key, line, now) { sleep() }

    private fun Ledger.finish(command: RunningCommand, now: Long) {
        processes.stop(command.process, Duration.ofSeconds(2))
        endCommand(command, "exit 0", now)
    }

    private fun Ledger.lease(id: Long) = status().leases.firstOrNull { it.id == id }

    private fun waitForPid(file: String): Long {
        val path = temp.resolve(file)
        val deadline = System.nanoTime() + 20_000_000_000
        while (!path.exists() || !path.readText().endsWith("\n")) if (System.nanoTime() < deadline) Thread.sleep(20) else fail("no $file")
        return path.readText().trim().toLong()
    }

    private fun Ledger.events() = status(100).events.reversed().map { listOfNotNull(it.type, it.detail).joinToString(": ") }

    /** The command stays, as after `kill -9` on the `dawr exec` that watched it. */
    private fun Ledger.abandon(command: RunningCommand) = write { it.execute("UPDATE execs SET exec_pid = 999999 WHERE id = ?", command.id) }

    @Test
    fun `a lease never ends as idle while its command runs, however far the clock jumps`() = withLedger { ledger ->
        val key = ledger.newLease(idle = 60)
        val command = ledger.run(key)

        listOf(161L, 7_300L, 50_000_000L).forEach { ledger.reap(it) }
        assertEquals(true, ledger.lease(key.id)?.running)

        ledger.finish(command, now = 50_000_000)
        ledger.reap(now = 50_000_059)
        assertEquals(false, ledger.lease(key.id)?.running)
        ledger.reap(now = 50_000_060)

        assertNull(ledger.lease(key.id))
        assertEquals(listOf("granted", "exec: sleep 50", "exec_ended: exit 0 (13888h 51m) sleep 50", "idle_expired"), ledger.events())
    }

    @Test
    fun `the last of several commands starts the idle time`() = withLedger { ledger ->
        val key = ledger.newLease(idle = 60)
        val first = ledger.run(key)
        val second = ledger.run(key, now = 110)

        ledger.finish(first, now = 500)
        ledger.reap(now = 5_000)
        assertEquals(500, ledger.lease(key.id)?.lastActivity)
        ledger.finish(second, now = 6_000)

        ledger.reap(now = 6_059)
        assertEquals(6_000, ledger.lease(key.id)?.lastActivity)
        ledger.reap(now = 6_060)
        assertNull(ledger.lease(key.id))
    }

    @Test
    fun `a heartbeat counts as activity`() = withLedger { ledger ->
        val key = ledger.newLease()
        val command = ledger.run(key)

        ledger.beat(command, now = 130)

        assertEquals(130, ledger.lease(key.id)?.lastActivity)
        assertNull(ledger.lossOf(command))
    }

    @Test
    fun `when something does not stop, the device stays held until that is gone`() = withLedger { ledger ->
        val key = ledger.newLease()
        val command = ledger.run(key)
        val left = sleep()
        val stuck = object : ProcessControl by processes {
            override fun stop(process: ProcessRef, grace: Duration) = left
        }

        assertFalse(ledger.stopCommand(command, stuck))
        processes.stop(command.process, Duration.ofSeconds(2))
        ledger.release(key, now = 110)
        ledger.reap(now = 5_000)
        assertEquals(listOf(true, true), ledger.lease(key.id)?.let { listOf(it.running, it.ending) })

        ledger.abandon(command)
        ledger.reap(now = 5_001)

        assertFalse(processes.isAlive(left))
        assertNull(ledger.lease(key.id))
    }

    @Test
    fun `without the suffix nothing starts`() = withLedger { ledger ->
        val key = ledger.newLease()
        val start = { error("started") }

        assertFailsWith<NotHolderException> { ledger.startCommand(HolderKey(key.id, "wrong234"), "x", 100, start) }
        assertFailsWith<NotHolderException> { ledger.startCommand(HolderKey(key.id, null), "x", 100, start) }
        assertFailsWith<UnknownLeaseException> { ledger.startCommand(HolderKey(9, "x"), "x", 100, start) }
        ledger.release(key, now = 101)
        assertFailsWith<UnknownLeaseException> { ledger.startCommand(key, "x", 102, start) }
    }

    @Test
    fun `a command does nothing before the ledger knows it`() = withLedger { ledger ->
        val out = temp.resolve("out")

        ledger.startCommand(ledger.newLease(), "x", 100) {
            val process = processes.start(listOf("sh", "-c", "sleep .1; echo x > '$out'; sleep 50"), System.getenv(), held = true).also { started += it }
            Thread.sleep(300)
            assertFalse(out.exists())
            process
        }

        assertTrue(waitUntil(Duration.ofSeconds(5)) { out.exists() })
    }

    @Test
    fun `a command that cannot start leaves nothing behind`() = withLedger { ledger ->
        val key = ledger.newLease()

        assertFailsWith<CannotRunException> { ledger.startCommand(key, "x", 100) { throw CannotRunException("x", 127) } }

        assertEquals(false, ledger.lease(key.id)?.running)
        assertEquals(listOf("granted"), ledger.events())
    }

    @Test
    fun `release lets the command finish, and holds the device until then`() = withLedger { ledger ->
        val key = ledger.newLease()
        val command = ledger.run(key)
        val ticket = assertIs<ClaimResult.Queued>(ledger.request(queue = true)).ticket

        assertTrue(ledger.release(key, now = 110).ending)

        assertEquals(true, ledger.lease(key.id)?.ending)
        assertNull(ledger.lossOf(command))
        listOf({ ledger.run(key, now = 111) }, { ledger.renew(key, now = 111) }, { ledger.release(key, now = 111) }).forEach { use ->
            assertEquals("Lease 1 is ending: released.", assertFailsWith<UnknownLeaseException> { use() }.message)
        }
        ledger.grantQueue(setOf("android:P"), now = 112)
        assertIs<Turn.Waiting>(ledger.checkIn(ticket, me, now = 112))

        ledger.finish(command, now = 120)

        assertNull(ledger.lease(key.id))
        ledger.grantQueue(setOf("android:P"), now = 121)
        assertIs<Turn.Granted>(ledger.checkIn(ticket, me, now = 121))
        assertEquals(listOf("granted", "exec: sleep 50", "queued", "ending: released", "exec_ended: exit 0 (20s) sleep 50", "released"), ledger.events().take(6))
        assertEquals("Lease 1 has ended: released.", assertFailsWith<UnknownLeaseException> { ledger.renew(key, now = 122) }.message)
    }

    @Test
    fun `a revoked lease tells its command why, and ends with it`() = withLedger { ledger ->
        val key = ledger.newLease()
        val command = ledger.run(key)

        ledger.revoke(key.id, "I need the phone", now = 110)

        assertEquals("revoked, I need the phone", ledger.lossOf(command))
        assertEquals(true, ledger.lease(key.id)?.ending)
        ledger.finish(command, now = 111)
        assertNull(ledger.lease(key.id))
        assertEquals("Lease 1 has ended: revoked, I need the phone.", assertFailsWith<UnknownLeaseException> { ledger.renew(key, now = 112) }.message)
    }

    @Test
    fun `a released lease can still be revoked while its command runs`() = withLedger { ledger ->
        val key = ledger.newLease()
        val command = ledger.run(key)
        ledger.release(key, now = 110)

        ledger.revoke(key.id, null, now = 111)

        assertEquals("revoked", ledger.lossOf(command))
    }

    @Test
    fun `revoke ends an unused lease at once, and needs an active one`() = withLedger { ledger ->
        val key = ledger.newLease()

        ledger.revoke(key.id, null, now = 110)

        assertNull(ledger.lease(key.id))
        assertFailsWith<ActionRefusedException> { ledger.revoke(key.id, null, now = 111) }
        assertEquals(listOf("granted", "revoked"), ledger.events())
    }

    @Test
    fun `a command that lost its dawr exec is stopped, and the lease keeps its last activity`() = withLedger { ledger ->
        val key = ledger.newLease(idle = 60)
        val command = ledger.run(key)
        ledger.beat(command, now = 130)
        ledger.abandon(command)

        ledger.reap(now = 150)

        assertFalse(processes.isAlive(command.process))
        assertEquals(130L to false, ledger.lease(key.id)?.let { it.lastActivity to it.running })
        assertEquals("exec_ended: stopped, because its `dawr exec` died (50s) sleep 50", ledger.events().last())
        ledger.reap(now = 190)
        assertNull(ledger.lease(key.id))
    }

    @Test
    fun `a command stays while its dawr exec lives, also under another parent`() = withLedger { ledger ->
        val key = ledger.newLease(idle = 60)
        val exec = sleep()
        val command = ledger.run(key)
        ledger.write { it.execute("UPDATE execs SET exec_pid = ? WHERE id = ?", exec.pid, command.id) }

        ledger.reap(now = 5_000)
        assertTrue(processes.isAlive(command.process))
        processes.stop(exec, Duration.ofSeconds(2))
        ledger.reap(now = 5_001)

        assertFalse(processes.isAlive(command.process))
    }

    @Test
    fun `a device is not granted again before an abandoned command is stopped`() = withLedger { ledger ->
        val key = ledger.newLease(idle = 60)
        val command = ledger.run(key)
        ledger.abandon(command)

        val next = assertIs<ClaimResult.Granted>(ledger.request(now = 5_000))

        assertEquals(2, next.key.id)
        assertFalse(processes.isAlive(command.process))
    }

    @Test
    fun `a command that ended with its dawr exec does not hold the lease`() = withLedger { ledger ->
        val key = ledger.newLease(idle = 60)
        val command = ledger.run(key)
        processes.stop(command.process, Duration.ofSeconds(2))
        ledger.abandon(command)

        ledger.reap(now = 110)
        assertEquals(false, ledger.lease(key.id)?.running)
        ledger.release(key, now = 111)

        assertNull(ledger.lease(key.id))
    }

    @Test
    fun `a lease does not end while its device boots, and a revoke is noticed`() = withLedger { ledger ->
        val key = ledger.newLease(idle = 60)
        val boot = ledger.startBoot(key, now = 100)

        ledger.reap(now = 50_000)
        assertEquals(true, ledger.lease(key.id)?.running)
        ledger.revoke(key.id, null, now = 50_001)
        assertEquals("revoked", ledger.lossOf(boot))
        ledger.endCommand(boot, "ready", now = 50_002)

        assertNull(ledger.lease(key.id))
        assertEquals(listOf("granted", "exec: dawr boot", "ending: revoked", "exec_ended: ready (13h 51m) dawr boot", "revoked"), ledger.events())
    }

    @Test
    fun `a dawr boot that died does not hold the lease`() = withLedger { ledger ->
        val key = ledger.newLease(idle = 60)
        val boot = ledger.startBoot(key, now = 100)
        ledger.write { it.execute("UPDATE execs SET exec_pid = 999999, child_pid = 999999 WHERE id = ?", boot.id) }

        ledger.reap(now = 159)
        assertEquals(false, ledger.lease(key.id)?.running)
        ledger.reap(now = 160)

        assertNull(ledger.lease(key.id))
        assertEquals(listOf("granted", "exec: dawr boot", "exec_ended: its `dawr boot` died (59s) dawr boot", "idle_expired"), ledger.events())
    }

    @Test
    fun `a dawr boot that died leaves the other processes of its session alone`() = withLedger { ledger ->
        val key = ledger.newLease()
        val boot = ledger.startBoot(key, now = 100)
        // As when a tool starts a shell in a new session, and the shell replaces itself with its last command.
        val leader = processes.start(listOf("sh", "-c", "sleep 50 & echo $! > '$temp/other'; exec sleep 50"), System.getenv()).also { started += it }
        val other = waitForPid("other")
        ledger.write { it.execute("UPDATE execs SET exec_pid = ?, child_pid = ?, child_start = ? WHERE id = ?", leader.pid, leader.pid, leader.startedAt, boot.id) }
        ProcessHandle.of(leader.pid).ifPresent { it.destroyForcibly() }
        processes.waitFor(leader)

        ledger.reap(now = 101)

        assertEquals(false, ledger.lease(key.id)?.running)
        assertEquals(true, ProcessHandle.of(other).map { it.isAlive }.orElse(false))
    }

    @Test
    fun `a lease ends with the process it is bound to`() = withLedger { ledger ->
        val owner = sleep()
        val request = ClaimRequest(Want(), "a", null, 60, boundPid = owner.pid)
        val key = assertIs<ClaimResult.Granted>(ledger.claim(request, setOf("android:P"), 100)).key
        val ticket = assertIs<ClaimResult.Queued>(ledger.request(queue = true)).ticket

        ledger.reap(now = 101)
        assertEquals(false, ledger.lease(key.id)?.ending)
        processes.stop(owner, Duration.ofSeconds(2))
        ledger.reap(now = 102)

        assertNull(ledger.lease(key.id))
        assertEquals("Lease 1 has ended: owner_dead.", assertFailsWith<UnknownLeaseException> { ledger.renew(key, now = 103) }.message)
        ledger.grantQueue(setOf("android:P"), now = 103)
        val next = assertIs<Turn.Granted>(ledger.checkIn(ticket, me, now = 103, boundPid = owner.pid)).lease.key
        ledger.reap(now = 104)
        assertNull(ledger.lease(next.id))
    }

    @Test
    fun `a command may finish when the process of its lease is gone`() = withLedger { ledger ->
        val owner = sleep()
        val key = assertIs<ClaimResult.Granted>(ledger.claim(ClaimRequest(Want(), "a", null, 60, boundPid = owner.pid), setOf("android:P"), 100)).key
        val command = ledger.run(key)
        processes.stop(owner, Duration.ofSeconds(2))

        ledger.reap(now = 102)
        ledger.reap(now = 103)

        assertEquals(true, ledger.lease(key.id)?.ending)
        assertNull(ledger.lossOf(command))
        ledger.finish(command, now = 104)
        assertNull(ledger.lease(key.id))
        assertEquals(listOf("granted", "exec: sleep 50", "ending: owner_dead", "exec_ended: exit 0 (4s) sleep 50", "owner_dead"), ledger.events())
    }

    @Test
    fun `the end of a command says which one it was and how long it took`() = withLedger { ledger ->
        val key = ledger.newLease()
        val first = ledger.run(key, line = "first ${"x".repeat(200)}")
        val second = ledger.run(key, now = 102, line = "second")

        ledger.finish(first, now = 190)
        ledger.finish(second, now = 105)

        val (firstEnd, secondEnd) = ledger.events().takeLast(2)
        assertEquals("exec_ended: exit 0 (1m) first ${"x".repeat(94)}...", firstEnd)
        assertEquals("exec_ended: exit 0 (3s) second", secondEnd)
    }

    @Test
    fun `events are deleted after 30 days, but not those of an active lease`() = withLedger { ledger ->
        val month = 30L * 24 * 60 * 60
        ledger.release(ledger.newLease(), now = 110)
        val command = ledger.run(ledger.newLease(), now = 111)

        ledger.reap(now = 110 + month)
        assertEquals(listOf("released", "granted", "exec: sleep 50"), ledger.events())
        ledger.reap(now = 200 + month)
        assertEquals(listOf("granted", "exec: sleep 50"), ledger.events())

        ledger.finish(command, now = 200 + month)
        assertEquals("exec_ended: exit 0 (720h 1m) sleep 50", ledger.events().last())
    }

    @Test
    fun `the event log hides the secrets of leases and tickets`() = withLedger { ledger ->
        val key = ledger.newLease()
        val command = ledger.run(key, line = "sh -c 'dawr renew $key' ${"x".repeat(1_000)}")
        ledger.finish(command, now = 101)

        val line = ledger.events()[1]
        assertTrue(line.startsWith("exec: sh -c 'dawr renew ${key.id}-***' xxx"), line)
        assertTrue(line.length < 600)

        ledger.finish(ledger.run(key, now = 102, line = "suite.sh --log=report_${key}_1.txt"), now = 103)
        assertEquals("exec: suite.sh --log=report_${key.id}-***_1.txt", ledger.events()[3])
    }
}
