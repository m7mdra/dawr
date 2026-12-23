package dawr.core

import dawr.core.DeviceKind.ANDROID_EMU
import dawr.core.DeviceKind.ANDROID_REAL
import dawr.core.DeviceState.ONLINE
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class QueueTest {
    @TempDir
    lateinit var temp: Path

    private val alive = ProcessHandle.current().pid()
    private val dead by lazy { ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-version").start().also { it.waitFor() }.pid() }

    private fun withLedger(block: (Ledger) -> Unit) = Ledger.open(DawrHome(temp)).use(block)

    private fun Ledger.device(name: String, kind: DeviceKind = ANDROID_EMU) = write {
        it.execute(
            "INSERT INTO devices(id, kind, native_id, name, os_num, state, last_seen) VALUES (?, ?, ?, ?, 34, ?, 100)",
            "android:$name", kind.id, "native-$name", name, ONLINE.id,
        )
    }

    private fun Ledger.all() = listDevices().map { it.device.id }.toSet()

    private fun Ledger.claim(owner: String, now: Long = 100, want: Want = Want(), idle: Long = 1_800, queue: Boolean = false) =
        claim(ClaimRequest(want, owner, "login", idle), all(), now, queue)

    private fun Ledger.hold(owner: String = "holder", want: Want = Want()) = assertIs<ClaimResult.Granted>(claim(owner, want = want)).key

    private fun Ledger.join(owner: String, now: Long = 100, want: Want = Want(), idle: Long = 1_800) =
        assertIs<ClaimResult.Queued>(claim(owner, now, want, idle, queue = true)).ticket

    private fun Ledger.handOut(now: Long = 100, answered: Set<String> = all()) = grantQueue(answered, now)

    private fun Ledger.collect(ticket: HolderKey, now: Long = 100) = assertIs<Turn.Granted>(checkIn(ticket, alive, now)).lease

    private fun Ledger.waiting(ticket: HolderKey, now: Long = 100, pid: Long = alive) = assertIs<Turn.Waiting>(checkIn(ticket, pid, now))

    private fun Ledger.holders() = status().leases.map { it.owner }

    private fun Ledger.eventTypes() = status(100).events.map { it.type }.reversed()

    @Test
    fun `a ticket that a person moved stays in front when old events are deleted`() = withLedger { ledger ->
        val later = 100L + 31 * 24 * 60 * 60
        ledger.device("one")
        ledger.hold()
        ledger.cancelAsPerson(ledger.join("gone").id, now = 100)
        val moved = ledger.join("moved")
        ledger.moveToFront(moved.id, now = 100)
        ledger.write { it.execute("UPDATE leases SET last_activity = ?", later) }
        ledger.waiting(moved, now = 100)

        ledger.reap(now = later)

        assertEquals(setOf("holder", "moved"), ledger.status(100).events.map { it.owner }.toSet())
        assertEquals(listOf("queued", "moved_to_front"), ledger.status(100).events.filter { it.ticketId == moved.id }.map { it.type }.reversed())
    }

    @Test
    fun `a claim joins the queue only when a match is held`() = withLedger { ledger ->
        assertIs<ClaimResult.NoMatch>(ledger.claim("a", queue = true))
        ledger.device("one")
        assertIs<ClaimResult.Granted>(ledger.claim("a", queue = true))
        assertIs<ClaimResult.Busy>(ledger.claim("b"))
        assertEquals(emptyList(), ledger.status().queue)

        val queued = assertIs<ClaimResult.Queued>(ledger.claim("b", now = 105, want = Want("android", WantedKind.EMULATOR, "one", 30), idle = 90, queue = true))

        assertTrue(Regex("1-[a-z0-9]{8}").matches("${queued.ticket}"), "${queued.ticket}")
        assertEquals(1, queued.position)
        assertEquals(listOf(Ticket(1, "b", "agent", "login", """{"platform":"android","kind":"emulator","device":"one","min_os":30}""", 0, 105)), ledger.status().queue)
        assertEquals(Event(105, "queued", ticketId = 1, owner = "b", detail = "login"), ledger.status().events.first())
        assertEquals(2, assertIs<ClaimResult.Queued>(ledger.claim("c", queue = true)).position)
    }

    @Test
    fun `a ticket counts for every device that it fits`() = withLedger { ledger ->
        val names = listOf("one", "two").onEach { ledger.device(it) }
        names.forEach { ledger.hold(want = Want(device = it)) }
        ledger.join("a", want = Want(device = "one"))
        ledger.join("b")
        val expected = mapOf("android:one" to 2, "android:two" to 1)

        assertEquals(expected, assertIs<ClaimResult.Busy>(ledger.claim("c")).held.associate { it.device.id to it.waiting })
        assertEquals(expected, ledger.listDevices().associate { it.device.id to it.waiting })
    }

    @Test
    fun `the position counts only those who wait for the same device`() = withLedger { ledger ->
        val names = listOf("one", "two").onEach { ledger.device(it) }
        names.forEach { ledger.hold(want = Want(device = it)) }

        val wants = listOf(Want(device = "one"), Want(device = "two"), Want("android"), Want(device = "one"))
        val queued = wants.map { assertIs<ClaimResult.Queued>(ledger.claim("a", want = it, queue = true)) }

        assertEquals(listOf(1, 1, 3, 3), queued.map { it.position })
        assertEquals(listOf(1, 1, 3, 3), queued.map { ledger.waiting(it.ticket).position })
    }

    @Test
    fun `tickets are served by priority and then in order`() = withLedger { ledger ->
        ledger.device("one")
        var key = ledger.hold()
        val tickets = listOf("a", "b", "c").associateWith { ledger.join(it) }
        ledger.write { it.execute("UPDATE tickets SET priority = 1 WHERE owner = 'c'") }

        listOf("c", "a", "b").forEach { next ->
            ledger.handOut()
            tickets.filterKeys { it in ledger.status().queue.map { ticket -> ticket.owner } }.values.forEach { ledger.waiting(it) }
            ledger.release(key, now = 100)
            ledger.handOut()
            assertEquals(listOf(next), ledger.holders())
            key = ledger.collect(tickets.getValue(next)).key
        }
        assertEquals(emptyList(), ledger.status().queue)
    }

    @Test
    fun `a free device goes to the queue before a new claim, and only to a ticket that it fits`() = withLedger { ledger ->
        ledger.device("one")
        ledger.device("two", ANDROID_REAL)
        val one = ledger.hold(want = Want(device = "one"))
        val two = ledger.hold(want = Want(device = "two"))
        val first = ledger.join("first", want = Want(device = "one"))
        val second = ledger.join("second", want = Want(device = "two"))
        ledger.release(two, now = 100)

        assertIs<ClaimResult.Busy>(ledger.claim("new"))

        ledger.waiting(first)
        assertEquals("android:two", ledger.collect(second).device.id)
        ledger.release(one, now = 100)
        assertEquals("android:one", ledger.run { handOut(); collect(first) }.device.id)
    }

    @Test
    fun `a device that did not answer is not handed out`() = withLedger { ledger ->
        ledger.device("one")
        val key = ledger.hold()
        val ticket = ledger.join("a")
        ledger.release(key, now = 100)

        ledger.handOut(answered = emptySet())
        ledger.waiting(ticket)
        ledger.handOut()
        ledger.collect(ticket)
    }

    @Test
    fun `nobody can use a lease before its ticket collects it`() = withLedger { ledger ->
        ledger.device("one")
        val key = ledger.hold()
        val ticket = ledger.join("a", idle = 60)
        ledger.release(key, now = 100)
        ledger.handOut(now = 200)

        assertEquals(listOf(false), ledger.status().leases.map { it.confirmed })
        listOf(null, ticket.secret, key.secret).forEach { secret ->
            assertFailsWith<NotHolderException> { ledger.renew(HolderKey(2, secret), now = 201) }
            assertFailsWith<NotHolderException> { ledger.release(HolderKey(2, secret), now = 201) }
        }

        val lease = ledger.collect(ticket, now = 300)

        assertEquals("android:one" to 60L, lease.device.id to lease.idleSecs)
        assertEquals(listOf(Lease(2, "android:one", "a", "agent", "login", grantedAt = 200, lastActivity = 300, idleSecs = 60, ending = false, confirmed = true, running = false)), ledger.status().leases)
        assertEquals(listOf("granted", "queued", "released", "granted", "collected"), ledger.eventTypes())
        assertEquals(listOf(1L, 1L), ledger.status().events.filter { it.leaseId == 2L }.map { it.ticketId })
        assertEquals(lease.key.id, ledger.renew(lease.key, now = 310).id)
        assertEquals("Ticket 1 was already used for lease 2.", assertFailsWith<UnknownTicketException> { ledger.checkIn(ticket, alive, now = 311) }.message)
        assertEquals("Ticket 1 was already used for lease 2.", assertFailsWith<UnknownTicketException> { ledger.cancel(ticket, now = 311) }.message)
    }

    @Test
    fun `a lease that is not collected in time goes to the next ticket`() = withLedger { ledger ->
        ledger.device("one")
        val key = ledger.hold()
        val first = ledger.join("first", idle = 5)
        val second = ledger.join("second")
        ledger.release(key, now = 100)
        ledger.handOut(now = 200)

        ledger.waiting(second, now = 200)
        ledger.waiting(second, now = 319)
        ledger.handOut(now = 319)
        assertEquals(listOf("first"), ledger.holders())
        ledger.waiting(second, now = 320)
        ledger.handOut(now = 320)

        assertEquals(listOf("second"), ledger.holders())
        assertEquals(listOf("unclaimed", "granted"), ledger.eventTypes().takeLast(2))
        assertEquals("Ticket 1 got lease 2, but nobody collected it within 120s.", assertFailsWith<UnknownTicketException> { ledger.checkIn(first, alive, now = 321) }.message)
        ledger.collect(second, now = 321)
    }

    @Test
    fun `a ticket without a running wait is cancelled after two minutes`() = withLedger { ledger ->
        ledger.device("one")
        ledger.hold()
        val never = ledger.join("never")
        val killed = ledger.join("killed")
        val running = ledger.join("running")
        ledger.waiting(killed, now = 110, pid = dead)
        ledger.waiting(running, now = 110)

        ledger.reap(now = 219)
        assertEquals(listOf("never", "killed", "running"), ledger.status().queue.map { it.owner })
        ledger.reap(now = 220)
        assertEquals(listOf("killed", "running"), ledger.status().queue.map { it.owner })
        ledger.reap(now = 5_000)

        assertEquals(listOf("running"), ledger.status().queue.map { it.owner })
        assertEquals(Event(5_000, "ticket_cancelled", ticketId = 2, owner = "killed", detail = "no `dawr wait` ran for 120s"), ledger.status().events.first { it.ticketId == 2L })
        assertEquals("Ticket 1 was cancelled: no `dawr wait` ran for 120s.", assertFailsWith<UnknownTicketException> { ledger.checkIn(never, alive, now = 5_000) }.message)
        assertEquals(1, ledger.waiting(running, now = 5_000).position)
    }

    @Test
    fun `repeated timed waits keep the place`() = withLedger { ledger ->
        ledger.device("one")
        val key = ledger.hold()
        val ticket = ledger.join("a")
        ledger.join("b").let { ledger.waiting(it) }

        var now = 100L
        repeat(5) {
            ledger.waiting(ticket, now)
            now += 50
            assertEquals(1, assertIs<Turn.Waiting>(ledger.stopWaiting(ticket, now)).position)
            now += 100
        }

        ledger.release(key, now)
        ledger.handOut(now)
        ledger.collect(ticket, now)
    }

    @Test
    fun `a wait that stops just after its turn came gets the device`() = withLedger { ledger ->
        ledger.device("one")
        val key = ledger.hold()
        val ticket = ledger.join("a")
        ledger.waiting(ticket)
        ledger.release(key, now = 100)
        ledger.handOut()

        val lease = assertIs<Turn.Granted>(ledger.stopWaiting(ticket, now = 101)).lease

        assertEquals("a", ledger.renew(lease.key, now = 102).owner)
    }

    @Test
    fun `cancel leaves the queue, and gives back a lease that was not collected`() = withLedger { ledger ->
        ledger.device("one")
        val key = ledger.hold()
        val first = ledger.join("first")
        val second = ledger.join("second")
        val third = ledger.join("third")

        assertEquals(1, ledger.cancel(first, now = 110).id)
        ledger.release(key, now = 111)
        ledger.handOut(now = 112)
        assertEquals(listOf("second"), ledger.holders())
        ledger.cancel(second, now = 113)

        assertEquals(emptyList(), ledger.holders())
        assertEquals(listOf("third"), ledger.status().queue.map { it.owner })
        assertEquals("Ticket 1 was cancelled: by its owner.", assertFailsWith<UnknownTicketException> { ledger.cancel(first, now = 114) }.message)
        assertFailsWith<UnknownTicketException> { ledger.checkIn(second, alive, now = 114) }
        ledger.handOut(now = 115)
        ledger.collect(third, now = 115)
    }

    @Test
    fun `only the owner of a ticket can use it, and the ledger keeps only a hash`() = withLedger { ledger ->
        ledger.device("one")
        ledger.hold()
        val mine = ledger.join("a")
        val other = ledger.join("b")
        val before = ledger.status()

        listOf(null, other.secret, mine.secret!!.dropLast(1)).forEach { secret ->
            val wrong = HolderKey(mine.id, secret)
            assertFailsWith<NotHolderException> { ledger.checkIn(wrong, alive, now = 110) }
            assertFailsWith<NotHolderException> { ledger.stopWaiting(wrong, now = 110) }
            assertFailsWith<NotHolderException> { ledger.cancel(wrong, now = 110) }
        }

        assertEquals("There is no ticket 9.", assertFailsWith<UnknownTicketException> { ledger.cancel(HolderKey(9, "x"), now = 110) }.message)
        assertEquals("Not the holder of ticket 1: the suffix is missing.", assertFailsWith<NotHolderException> { ledger.cancel(HolderKey(1, null), now = 110) }.message)
        assertEquals(before, ledger.status())
        val hashes = ledger.read { db -> db.query("SELECT token_hash FROM tickets") { it.getString(1) } }
        assertTrue(hashes.all { Regex("[0-9a-f]{64}").matches(it) && mine.secret !in it })
    }

    @Test
    fun `the first ticket with a running wait is the one that keeps looking`() = withLedger { ledger ->
        ledger.device("one")
        ledger.hold()
        val (a, b, c) = listOf("a", "b", "c").map { ledger.join(it) }

        assertEquals(listOf(2 to true, 3 to false), listOf(ledger.waiting(b), ledger.waiting(c)).map { it.position to it.first })
        assertEquals(1 to true, ledger.waiting(a, now = 101).let { it.position to it.first })
        assertEquals(false, ledger.waiting(b, now = 102).first)
        assertEquals(true, ledger.waiting(b, now = 131).first, "the wait of a was not seen for 30s")
        ledger.waiting(a, now = 132)
        ledger.stopWaiting(a, now = 133)
        assertEquals(true, ledger.waiting(b, now = 134).first)
    }

    @Test
    fun `a wait stays seen after the clock was set back`() = withLedger { ledger ->
        ledger.device("one")
        ledger.hold()
        val ticket = ledger.join("a", now = 1_000)
        ledger.waiting(ticket, now = 1_000)

        ledger.waiting(ticket, now = 500)

        assertEquals(listOf(500L), ledger.read { db -> db.query("SELECT waiter_seen FROM tickets") { it.getLong(1) } })
    }

    @Test
    fun `handing out from many processes at once gives one lease per device`() {
        withLedger { ledger -> ledger.device("one"); ledger.device("two") }
        repeat(20) {
            withLedger { ledger ->
                val keys = List(2) { ledger.hold() }
                repeat(4) { ledger.join("t$it") }
                keys.forEach { ledger.release(it, now = 100) }
            }
            val barrier = CyclicBarrier(8)
            Executors.newFixedThreadPool(8).use { pool ->
                List(8) { pool.submit(Callable { withLedger { ledger -> barrier.await(); ledger.handOut() } }) }.forEach { it.get() }
            }
            withLedger { ledger ->
                assertEquals(listOf("t0", "t1"), ledger.holders().sorted())
                assertEquals(listOf("t2", "t3"), ledger.status().queue.map { it.owner })
                ledger.write { it.execute("DELETE FROM tickets"); it.execute("DELETE FROM leases") }
            }
        }
    }
}
