package dawr.core

import dawr.core.DeviceKind.ANDROID_REAL
import dawr.core.DeviceState.OFFLINE
import dawr.core.DeviceState.ONLINE
import dawr.core.DeviceState.OUT_OF_SERVICE
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class PeopleTest {
    @TempDir
    lateinit var temp: Path

    private fun withLedger(block: (Ledger) -> Unit) = Ledger.open(DawrHome(temp)).use(block)

    private fun withOwnLedger(name: String?, block: (Ledger) -> Unit) = Ledger.open(DawrHome(temp.resolve(checkNotNull(name)))).use(block)

    private fun Ledger.phone(name: String = "one") = write {
        it.execute(
            "INSERT INTO devices(id, kind, native_id, name, os_num, state, last_seen) VALUES (?, ?, ?, ?, 34, ?, 100)",
            "android:$name", ANDROID_REAL.id, "native-$name", name, ONLINE.id,
        )
    }

    private fun Ledger.all() = listDevices().map { it.device.id }.toSet()

    private fun Ledger.agent(owner: String = "agent", now: Long = 100, queue: Boolean = false) =
        claim(ClaimRequest(Want(), owner, "login", 1_800), all(), now, queue)

    private fun Ledger.hold(owner: String = "agent") = assertIs<ClaimResult.Granted>(agent(owner)).key

    private fun Ledger.join(owner: String, now: Long = 100) = assertIs<ClaimResult.Queued>(agent(owner, now, queue = true)).ticket

    private fun Ledger.take(length: Long? = null, now: Long = 100, answered: Set<String> = all()) =
        claimAsPerson("android:one", "Sam", "a demo", length, answered, now)

    private fun Ledger.queue(now: Long = 100) = queueAsPerson("android:one", "Sam", null, all(), now)

    private fun Ledger.lease() = status().leases.singleOrNull()

    private fun Ledger.lastEvent() = status(1).events.single()

    /** A command that runs on a lease, without a process. */
    private fun Ledger.command(lease: Long, startedAt: Long = 100, line: String = "adb shell") = write {
        val me = refOf(ProcessHandle.current().pid())
        val id = it.query(
            "INSERT INTO execs(lease_id, exec_pid, child_pid, child_start, started_at) VALUES (?, ?, ?, ?, ?) RETURNING id",
            lease, me.pid, me.pid, me.startedAt, startedAt,
        ) { row -> row.getLong("id") }.single()
        it.record(Event(startedAt, "exec", "android:one", lease, owner = "agent", detail = line))
        RunningCommand(id, lease, me)
    }

    private fun refusal(block: () -> Unit) = assertFailsWith<ActionRefusedException> { block() }.message

    @Test
    fun `a person holds a device until they release it`() = withLedger { ledger ->
        ledger.phone()

        assertEquals(Lease(1, "android:one", "Sam", "human", "a demo", 100, 100, null, ending = false, confirmed = true, running = false), ledger.take())

        assertEquals(Event(100, "granted", "android:one", 1, owner = "Sam", detail = "a demo"), ledger.lastEvent())
        assertIs<ClaimResult.Busy>(ledger.agent(now = 1_000_000))
        assertFailsWith<NotHolderException> { ledger.release(HolderKey(1, "abcd2345"), 200) }
        ledger.releaseAsPerson(1, 1_000_000)
        assertEquals(Event(1_000_000, "released", "android:one", 1, owner = "Sam"), ledger.lastEvent())
        assertIs<ClaimResult.Granted>(ledger.agent(now = 1_000_000))
    }

    @Test
    fun `a person's lease ends when its time is over`() = withLedger { ledger ->
        ledger.phone()
        assertEquals(7_300, ledger.take(length = 7_200).expiresAt)

        ledger.reap(7_299)
        assertEquals(7_300, ledger.lease()?.expiresAt)
        ledger.reap(7_300)

        assertEquals(null, ledger.lease())
        assertEquals(Event(7_300, "expired", "android:one", 1, owner = "Sam"), ledger.lastEvent())
    }

    @Test
    fun `a person cannot claim a device that is held, away or waited for`() = withLedger { ledger ->
        ledger.phone()
        val key = ledger.hold()
        assertEquals("agent holds one.", refusal { ledger.take() })
        val ticket = ledger.join("next")
        ledger.release(key, 100)

        assertEquals("next holds one.", refusal { ledger.take() })
        assertEquals("next", ledger.lease()?.owner)

        ledger.cancel(ticket, 100)
        assertEquals("one did not answer the last look.", refusal { ledger.take(answered = emptySet()) })
        ledger.write { it.execute("UPDATE devices SET state = 'offline'") }
        assertEquals("one is offline.", refusal { ledger.take() })
        assertEquals("There is no device android:two.", refusal { ledger.claimAsPerson("android:two", "Sam", null, null, ledger.all(), 100) })
        assertEquals(null, ledger.lease())
    }

    @Test
    fun `an agent reads why a person ended a lease that it had not collected yet`() {
        val actions = listOf<Pair<String, (Ledger, Long) -> Unit>>(
            "released, by a person in the app" to { ledger, id -> ledger.releaseAsPerson(id, 100) },
            "revoked, I need it" to { ledger, id -> ledger.revoke(id, "I need it", 100) },
            "revoked" to { ledger, id -> ledger.revoke(id, null, 100) },
            "taken_over, a demo" to { ledger, id -> ledger.takeOver(id, "Sam", "a demo", ledger.all(), 100) },
        )
        withLedger { ledger ->
            ledger.phone()
            actions.forEach { (reason, act) ->
                val key = ledger.hold()
                val ticket = ledger.join("next")
                ledger.release(key, 100)
                ledger.grantQueue(ledger.all(), 100)
                val lease = ledger.lease()!!.id

                act(ledger, lease)

                val expected = "Ticket ${ticket.id} got lease $lease, but that ended before anyone collected it: $reason."
                listOf({ ledger.checkIn(ticket, 1, 100) }, { ledger.stopWaiting(ticket, 100) }, { ledger.cancel(ticket, 100) })
                    .forEach { assertEquals(expected, assertFailsWith<UnknownTicketException> { it() }.message) }
            }
        }
    }

    @Test
    fun `a person gets the device they asked for, not one whose name differs only in case`() = withLedger { ledger ->
        ledger.phone("Mac")
        ledger.phone("mac")
        val lease = assertIs<ClaimResult.Granted>(ledger.claim(ClaimRequest(Want(device = "android:mac"), "agent", null, 1_800), ledger.all(), 100)).key.id
        assertEquals("android:mac", ledger.lease()?.deviceId)

        ledger.takeOver(lease, "Sam", null, ledger.all(), 100)

        assertEquals("android:mac" to "Sam", ledger.lease()?.let { it.deviceId to it.owner })
        ledger.queueAsPerson("android:mac", "Sam", null, ledger.all(), 100)
        assertEquals(1, ledger.status().queue.size)
    }

    @Test
    fun `a person's ticket needs no waiter, and its lease is theirs at once`() = withLedger { ledger ->
        ledger.phone()
        val key = ledger.hold()
        assertEquals(Ticket(1, "Sam", "human", null, """{"device":"android:one"}""", 0, 100), ledger.queue())
        assertEquals("You already wait for one.", refusal { ledger.queue() })

        ledger.reap(1_500)
        assertEquals(1, ledger.status().queue.size)
        ledger.release(key, 1_500)
        ledger.grantQueue(ledger.all(), 1_500)

        assertEquals(Lease(2, "android:one", "Sam", "human", null, 1_500, 1_500, null, ending = false, confirmed = true, running = false), ledger.lease())
        ledger.reap(1_000_000)
        assertEquals(2, ledger.lease()?.id)
    }

    @Test
    fun `a person who queues for a device that is free by now gets it`() = withLedger { ledger ->
        ledger.phone()

        ledger.queue()

        assertEquals("Sam", ledger.lease()?.owner)
        assertEquals(emptyList(), ledger.status().queue)
    }

    @Test
    fun `release by a person lets the command of an agent finish`() = withLedger { ledger ->
        ledger.phone()
        val key = ledger.hold()
        val command = ledger.command(key.id)

        ledger.releaseAsPerson(1, 100)

        assertEquals(true, ledger.lease()?.ending)
        assertEquals(null, ledger.lossOf(command))
        assertEquals("Lease 1 is ending: released, by a person in the app.", assertFailsWith<UnknownLeaseException> { ledger.renew(key, 100) }.message)
        assertEquals("Lease 1 is already ending.", refusal { ledger.releaseAsPerson(1, 100) })
        ledger.endCommand(command, "exit 0", 110)
        assertEquals(Event(110, "released", "android:one", 1, owner = "agent", detail = "by a person in the app"), ledger.lastEvent())
        assertEquals("Lease 1 has ended.", refusal { ledger.releaseAsPerson(1, 100) })
    }

    @Test
    fun `revoke also stops a command that may finish after a release`() = withLedger { ledger ->
        ledger.phone()
        val key = ledger.hold()
        val command = ledger.command(key.id)
        ledger.release(key, 100)

        ledger.revoke(1, "I need the phone", 100)

        assertEquals("revoked, I need the phone", ledger.lossOf(command))
        ledger.endCommand(command, "stopped", 105)
        assertEquals("Lease 1 has ended.", refusal { ledger.revoke(1, null, 100) })
    }

    @Test
    fun `take over gives the device to the person before anyone who waits`() = withLedger { ledger ->
        ledger.phone()
        ledger.hold()
        ledger.join("next")
        ledger.join("last")

        ledger.takeOver(1, "Sam", "a demo in five minutes", ledger.all(), 100)

        assertEquals("Sam", ledger.lease()?.owner)
        assertEquals(listOf("next", "last"), ledger.status().queue.map { it.owner })
        assertEquals(
            Event(100, "taken_over", "android:one", 1, owner = "agent", detail = "a demo in five minutes"),
            ledger.status().events.first { it.type == "taken_over" },
        )
    }

    @Test
    fun `a device that is taken over stays held until the command has stopped`() = withLedger { ledger ->
        ledger.phone()
        val key = ledger.hold()
        val command = ledger.command(key.id)
        ledger.join("next")

        ledger.takeOver(1, "Sam", null, ledger.all(), 100)

        assertEquals("taken_over", ledger.lossOf(command))
        ledger.grantQueue(ledger.all(), 101)
        assertEquals(1, ledger.lease()?.id)
        assertEquals(listOf("Sam", "next"), ledger.status().queue.map { it.owner })
        ledger.endCommand(command, "stopped", 105)
        ledger.grantQueue(ledger.all(), 105)
        assertEquals("Sam", ledger.lease()?.owner)
    }

    @Test
    fun `a person who waits already gets one lease from a take over`() = withLedger { ledger ->
        ledger.phone()
        ledger.hold()
        ledger.join("next")
        ledger.queue()

        ledger.takeOver(1, "Sam", null, ledger.all(), 100)

        assertEquals("Sam", ledger.lease()?.owner)
        assertEquals(listOf("next"), ledger.status().queue.map { it.owner })
    }

    @Test
    fun `a device out of service is hidden from every claim until it is restored`() = withLedger { ledger ->
        ledger.phone()
        val key = ledger.hold()
        assertEquals("agent holds one.", refusal { ledger.takeOutOfService("android:one", 100) })
        ledger.release(key, 100)

        ledger.takeOutOfService("android:one", 100)

        assertEquals(Event(100, "device_state", "android:one", detail = "online to out_of_service"), ledger.lastEvent())
        assertIs<ClaimResult.NoMatch>(ledger.agent())
        assertEquals("one is out of service.", refusal { ledger.take() })
        ledger.restore("android:one", 110)
        assertEquals(OFFLINE, ledger.status().devices.single().state)
        assertEquals(Event(110, "device_state", "android:one", detail = "out_of_service to offline"), ledger.lastEvent())
        assertEquals("one is not out of service.", refusal { ledger.restore("android:one", 110) })
    }

    @Test
    fun `a computer is online again when it is restored`() = withLedger { ledger ->
        ledger.addDevice("computer", DeviceKind.DESKTOP, "Computer", 100)
        ledger.takeOutOfService("manual:Computer", 100)
        assertEquals(OUT_OF_SERVICE, ledger.status().devices.single().state)

        ledger.restore("manual:Computer", 100)

        assertEquals(ONLINE, ledger.status().devices.single().state)
    }

    @Test
    fun `a person can cancel and reorder the tickets of others`() = withLedger { ledger ->
        ledger.phone()
        ledger.hold()
        val tickets = listOf("a", "b", "c").map { ledger.join(it) }

        ledger.moveToFront(3, 100)
        ledger.moveToFront(2, 100)

        assertEquals(listOf("b", "c", "a"), ledger.status().queue.map { it.owner })
        assertEquals(Event(100, "moved_to_front", ticketId = 2, owner = "b"), ledger.lastEvent())
        ledger.cancelAsPerson(3, 100)
        assertEquals("Ticket 3 was cancelled: by a person in the app.", assertFailsWith<UnknownTicketException> { ledger.cancel(tickets[2], 100) }.message)
        assertEquals("Ticket 3 does not wait any more.", refusal { ledger.cancelAsPerson(3, 100) })
        assertEquals("Ticket 3 does not wait any more.", refusal { ledger.moveToFront(3, 100) })
    }

    @Test
    fun `an agent reads where a person ended its lease or its ticket`() = withLedger { ledger ->
        ledger.phone()
        val key = ledger.hold()
        ledger.command(key.id)
        ledger.releaseAsPerson(1, 100, terminalUser = "Sam")

        assertEquals("Lease 1 is ending: released, by a person in dawr ui.", assertFailsWith<UnknownLeaseException> { ledger.renew(key, 100) }.message)
    }

    /** Each action of a person in a ledger that allows it, with the event that shows its use in a terminal. */
    private val inTerminal: List<Triple<(Ledger) -> Unit, (Ledger) -> Unit, Event>> = run {
        val sam = "Sam"
        fun used(action: String, lease: Long? = null, ticket: Long? = null) = Event(100, "used_dawr_ui", "android:one", lease, ticket, sam, action)
        val busy = { ledger: Ledger -> ledger.hold(); Unit }
        val mine = { ledger: Ledger -> ledger.claimAsPerson("android:one", sam, null, null, setOf("android:one"), 90); Unit }
        val queue = { ledger: Ledger -> ledger.hold(); ledger.queueAsPerson("android:one", sam, null, emptySet(), 90); Unit }
        listOf(
            Triple({ _ -> }, { it.claimAsPerson("android:one", sam, null, null, setOf("android:one"), 100, sam) }, used("claim", lease = 1)),
            Triple(busy, { it.queueAsPerson("android:one", sam, null, emptySet(), 100, sam) }, used("queue", ticket = 1)),
            Triple(busy, { it.releaseAsPerson(1, 100, sam) }, used("release", lease = 1)),
            Triple(busy, { it.revoke(1, "too long", 100, sam) }, used("revoke", lease = 1)),
            Triple(busy, { it.takeOver(1, sam, "a demo", emptySet(), 100, sam) }, used("take over", lease = 1)),
            Triple({ mine(it); it.claim(ClaimRequest(Want(device = "android:one"), "asker", null, 60), it.all(), 95, queue = true, Ask("one short test")) }, { it.declineAsPerson(1, "later", 100, sam) }, used("decline", lease = 1)),
            Triple({ _ -> }, { it.takeOutOfService("android:one", 100, sam) }, used("out of service")),
            Triple({ it.takeOutOfService("android:one", 90) }, { it.restore("android:one", 100, sam) }, used("restore")),
            Triple(queue, { it.cancelAsPerson(1, 100, sam) }, used("cancel", ticket = 1).copy(deviceId = null)),
            Triple(queue, { it.moveToFront(1, 100, sam) }, used("front", ticket = 1).copy(deviceId = null)),
        )
    }

    @Test
    fun `the event log shows what was done in a terminal`() {
        for ((prepare, act, event) in inTerminal) withOwnLedger(event.detail) { ledger ->
            ledger.phone()
            prepare(ledger)
            act(ledger)
            assertEquals(listOf(event), ledger.status().events.filter { it.type == "used_dawr_ui" })
        }
    }

    @Test
    fun `nothing happens in a terminal that the event log cannot show`() {
        for ((prepare, act, event) in inTerminal) withOwnLedger(event.detail) { ledger ->
            ledger.phone()
            prepare(ledger)
            ledger.write { it.execute("CREATE TRIGGER full BEFORE INSERT ON events WHEN NEW.type = 'used_dawr_ui' BEGIN SELECT RAISE(ABORT, 'disk full'); END") }
            val before = ledger.status()

            assertFailsWith<SQLException>(event.detail) { act(ledger) }

            assertEquals(before, ledger.status(), event.detail)
        }
    }

    @Test
    fun `the board shows each device with its lease and last command`() = withLedger { ledger ->
        ledger.phone()
        ledger.phone("two")
        val key = ledger.hold()
        assertEquals(listOf(null, null), ledger.board().cards.map { it.lastCommand })
        val first = ledger.command(key.id, startedAt = 110, line = "gradlew connectedCheck")
        ledger.command(key.id, startedAt = 120, line = "adb logcat")
        ledger.hold("next")

        val board = ledger.board(eventLimit = 1)

        assertEquals(listOf("android:one" to "adb logcat", "android:two" to null), board.cards.map { it.device.id to it.lastCommand })
        assertEquals(listOf(110L, null), board.cards.map { it.runningSince })
        assertEquals(listOf("agent", "next"), board.cards.map { it.lease?.owner })
        ledger.endCommand(first, "exit 0", 130)
        assertEquals(120, ledger.board().cards.first().runningSince)
        assertEquals("exec_ended", ledger.board(eventLimit = 1).events.single().type)
    }
}
