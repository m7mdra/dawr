package dawr.core

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import org.junit.jupiter.api.io.TempDir

class RequestsTest {
    @TempDir
    lateinit var temp: Path

    private val both = setOf("android:P", "android:Q")

    private fun withLedger(block: (Ledger) -> Unit) = Ledger.open(DawrHome(temp)).use { ledger ->
        listOf("P", "Q").forEach { name ->
            ledger.write { it.execute("INSERT INTO devices(id, kind, native_id, name, state, last_seen) VALUES (?, 'android_real', ?, ?, 'online', 1)", "android:$name", name, name) }
        }
        block(ledger)
    }

    private fun Ledger.claim(owner: String, ask: Ask? = null, device: String? = "P", now: Long = 100) =
        claim(ClaimRequest(Want(device = device), owner, null, 60), both, now, queue = true, ask)

    private fun Ledger.hold(owner: String = "holder", device: String = "P") = assertIs<ClaimResult.Granted>(claim(owner, device = device)).key

    private fun Ledger.ask(owner: String, reason: String = "one short test", lost: HolderKey? = null, now: Long = 100) =
        assertIs<ClaimResult.Queued>(claim(owner, Ask(reason, lost), now = now))

    private fun Ledger.lease(id: Long) = status().leases.firstOrNull { it.id == id }

    private fun Ledger.lastEvent() = status().events.first().let { listOfNotNull(it.type, it.owner, it.detail).joinToString(": ") }

    private fun Ledger.waiting(ticket: HolderKey) = assertIs<Turn.Waiting>(checkIn(ticket, 1, now = 110))

    /** Its process is long gone. */
    private fun Ledger.run(key: HolderKey) = startCommand(key, "test", 100) { ProcessRef(999_999, System.currentTimeMillis()) }

    @Test
    fun `the holder learns who asks and why, and nothing else changes`() = withLedger { ledger ->
        val key = ledger.hold()
        val command = ledger.run(key)
        val before = ledger.lease(key.id)

        ledger.ask("asker", "one short test", now = 105)

        assertEquals(Request(key.id, 1, "asker", "one short test", 105), ledger.request(key, now = 106))
        assertEquals(before, ledger.lease(key.id))
        assertNull(ledger.lossOf(command))
        assertEquals("asked: asker: one short test", ledger.lastEvent())
        assertEquals(listOf("one short test"), ledger.status().requests.map { it.reason })
        assertFailsWith<NotHolderException> { ledger.request(HolderKey(key.id, "wrong234"), now = 106) }
    }

    @Test
    fun `a decline reaches the one who asked, who keeps the place in the queue`() = withLedger { ledger ->
        val key = ledger.hold()
        val asked = ledger.ask("asker")
        assertEquals(false to null, ledger.waiting(asked.ticket).request?.let { it.seen to it.declined })

        ledger.decline(key, "ten more minutes", now = 107)

        assertEquals("ten more minutes", ledger.waiting(asked.ticket).request?.declined)
        assertEquals("declined: holder: ten more minutes", ledger.status().events.first { it.type == "declined" }.let { "${it.type}: ${it.owner}: ${it.detail}" })
        assertEquals(1, ledger.status().queue.size)
        assertNull(ledger.request(key, now = 108))
        assertEquals("Nobody asks for lease ${key.id}.", assertFailsWith<NoRequestException> { ledger.decline(key, "no", now = 109) }.message)
    }

    @Test
    fun `free devices that fit can be used instead of the one that is held`() = withLedger { ledger ->
        ledger.write { db ->
            db.execute("UPDATE devices SET os_num = 30")
            listOf(
                listOf("android:avd:A", "android_emu", "online", 34), listOf("android:R", "android_real", "shutdown", 34), listOf("android:S", "android_real", "online", 34),
                listOf("android:T", "android_real", "offline", 34), listOf("android:U", "android_real", "out_of_service", 34), listOf("ios:V", "ios_real", "online", 27),
            ).forEach { (id, kind, state, os) -> db.execute("INSERT INTO devices(id, kind, native_id, name, state, os_num, last_seen) VALUES (?, ?, ?, ?, ?, ?, 1)", id, kind, id, id, state, os) }
        }
        ledger.hold()
        ledger.hold(device = "Q")
        val asked = ledger.ask("asker").ticket

        assertEquals(listOf("android:S", "android:R", "android:avd:A"), ledger.freeInstead(asked).map { it.id })

        ledger.write { it.execute("UPDATE tickets SET want = '{\"device\":\"android:P\",\"kind\":\"real\",\"min_os\":34}'") }
        assertEquals(emptyList(), ledger.freeInstead(asked).map { it.id })
        ledger.write { it.execute("UPDATE devices SET os_num = 34 WHERE id = 'android:P'") }
        assertEquals(listOf("android:S", "android:R"), ledger.freeInstead(asked).map { it.id })
        ledger.cancel(asked, now = 106)
        assertEquals(emptyList(), ledger.freeInstead(asked))
    }

    @Test
    fun `only the holder can decline`() = withLedger { ledger ->
        val key = ledger.hold()
        ledger.ask("asker")

        listOf("wrong234", null).forEach { secret -> assertFailsWith<NotHolderException> { ledger.decline(HolderKey(key.id, secret), "no", now = 107) } }

        assertNotNull(ledger.request(key, now = 108))
    }

    @Test
    fun `a person declines without a key`() = withLedger { ledger ->
        val lease = ledger.claimAsPerson("android:P", "Sam", null, null, both, now = 100)
        val asked = ledger.ask("asker")

        ledger.declineAsPerson(lease.id, "after lunch", now = 107)

        assertEquals("after lunch", ledger.waiting(asked.ticket).request?.declined)
        assertFailsWith<ActionRefusedException> { ledger.declineAsPerson(lease.id, "no", now = 108) }
    }

    @Test
    fun `nobody can ask twice for the same lease`() = withLedger { ledger ->
        val key = ledger.hold()
        ledger.ask("first")

        val second = ledger.ask("second")
        assertEquals("first has already asked for this device", second.notAsked?.reason)
        ledger.decline(key, "no", now = 107)
        assertEquals("the holder has already declined: no", ledger.ask("third").notAsked?.reason)

        assertEquals(3, ledger.status().queue.size)
        assertNull(ledger.request(key, now = 108))
    }

    @Test
    fun `a no is also for the one who could not ask because of another request`() = withLedger { ledger ->
        val key = ledger.hold()
        ledger.ask("first")
        val second = ledger.ask("second", now = 106).ticket
        val quiet = assertIs<ClaimResult.Queued>(ledger.claim("quiet")).ticket
        assertEquals("not_asked: second: first has already asked for this device", ledger.status().events.first { it.type == "not_asked" }.let { "${it.type}: ${it.owner}: ${it.detail}" })
        assertNull(ledger.waiting(second).request)

        ledger.decline(key, "ten more minutes", now = 109)

        assertEquals("ten more minutes", ledger.waiting(second).request?.declined)
        assertNull(ledger.waiting(quiet).request)
        ledger.release(key, now = 111)
        assertNull(ledger.waiting(second).request)
    }

    @Test
    fun `a request ends when the one who asked leaves, and then someone else can ask`() = withLedger { ledger ->
        val key = ledger.hold()
        val asked = ledger.ask("first")
        assertNull(asked.notAsked)

        ledger.cancel(asked.ticket, now = 106)
        assertNull(ledger.request(key, now = 107))

        assertNull(ledger.ask("second").notAsked)
        assertEquals("second", ledger.request(key, now = 108)?.owner)
    }

    @Test
    fun `a release is a yes, and the request ends with the lease`() = withLedger { ledger ->
        val key = ledger.hold()
        val asked = ledger.ask("asker")

        ledger.release(key, now = 107)

        ledger.grantQueue(both, now = 108)
        val next = assertIs<Turn.Granted>(ledger.checkIn(asked.ticket, 1, now = 108)).lease.key
        assertNull(ledger.request(next, now = 109))
        assertEquals(emptyList(), ledger.status().requests)
    }

    private fun Ledger.order() = status().queue.map { it.owner }

    @Test
    fun `after a yes the one who asked goes before agents that have waited longer, and behind people`() = withLedger { ledger ->
        val key = ledger.hold()
        ledger.claim("patient")
        ledger.ask("asker")
        ledger.write { it.execute("INSERT INTO tickets(owner, owner_kind, want, created_at, token_hash, status) VALUES ('Kim', 'human', '{\"device\":\"android:Q\"}', 101, 'x', 'waiting')") }
        ledger.takeRequest(key.id, now = 105)
        assertEquals(listOf("patient", "asker", "Kim"), ledger.order())

        ledger.release(key, now = 107)

        assertEquals(listOf("Kim", "asker", "patient"), ledger.order())
    }

    @Test
    fun `a yes does not go before an agent that a person moved to the front`() = withLedger { ledger ->
        val key = ledger.hold()
        ledger.claim("patient")
        ledger.ask("asker")
        val moved = assertIs<ClaimResult.Queued>(ledger.claim("moved")).ticket
        ledger.takeRequest(key.id, now = 105)
        ledger.moveToFront(moved.id, now = 106)

        ledger.release(key, now = 107)

        assertEquals(listOf("moved", "asker", "patient"), ledger.order())
    }

    @Test
    fun `after a yes the one who asked keeps the place that a person gave it`() = withLedger { ledger ->
        val key = ledger.hold()
        ledger.claim("patient")
        val asker = ledger.ask("asker").ticket
        val moved = assertIs<ClaimResult.Queued>(ledger.claim("moved")).ticket
        ledger.takeRequest(key.id, now = 105)
        listOf(asker, moved).forEach { ledger.moveToFront(it.id, now = 106) }

        ledger.release(key, now = 107)

        assertEquals(listOf("moved", "asker", "patient"), ledger.order())
    }

    @Test
    fun `the yes of a person counts too`() = withLedger { ledger ->
        ledger.claimAsPerson("android:P", "Sam", null, null, both, now = 100)
        ledger.claim("patient")
        ledger.ask("asker")
        val lease = ledger.takeRequestsToPeople(now = 105).single().leaseId

        ledger.releaseAsPerson(lease, now = 107)

        assertEquals(listOf("asker", "patient"), ledger.order())
    }

    @Test
    fun `only a holder who has seen the request can say yes`() = withLedger { ledger ->
        val key = ledger.hold()
        ledger.claim("patient")
        ledger.ask("asker")

        ledger.release(key, now = 107)

        assertEquals(listOf("patient", "asker"), ledger.order())
    }

    @Test
    fun `a lease that ends without its holder is not a yes`() = withLedger { ledger ->
        val key = ledger.hold()
        ledger.claim("patient")
        ledger.ask("asker")
        ledger.takeRequest(key.id, now = 105)

        ledger.revoke(key.id, null, now = 107)

        assertEquals(listOf("patient", "asker"), ledger.order())
    }

    @Test
    fun `asking needs one device that someone holds`() = withLedger { ledger ->
        ledger.hold()
        ledger.claim("other", device = "Q")

        val message = assertFailsWith<AmbiguousAskException> { ledger.claim("asker", Ask("a test"), device = null) }.message

        assertContains(message.orEmpty(), "android:P, android:Q")
        assertEquals(emptyList(), ledger.status().queue)
    }

    @Test
    fun `a free device needs no request`() = withLedger { ledger ->
        assertIs<ClaimResult.Granted>(ledger.claim("asker", Ask("a test")))

        assertEquals(emptyList(), ledger.status().requests)
    }

    @Test
    fun `the agent that lost its device to a person goes in front of other agents, and behind people`() = withLedger { ledger ->
        val lost = ledger.hold("agent")
        val other = assertIs<ClaimResult.Queued>(ledger.claim("other")).ticket
        ledger.takeOver(lost.id, "Sam", null, both, now = 101)
        ledger.write { it.execute("INSERT INTO tickets(owner, owner_kind, want, created_at, token_hash, status) VALUES ('Kim', 'human', '{\"device\":\"android:P\"}', 101, 'x', 'waiting')") }

        val back = ledger.ask("agent", lost = lost, now = 102)

        assertNull(back.notAsked)
        assertEquals(2, back.position)
        assertEquals(listOf("Kim", "agent", "other"), ledger.status().queue.map { it.owner })
        assertEquals(3, ledger.waiting(other).position)
    }

    @Test
    fun `asking back is a normal request once the person has given the device back`() = withLedger { ledger ->
        val lost = ledger.hold("agent")
        ledger.takeOver(lost.id, "Sam", null, both, now = 101)
        ledger.releaseAsPerson(ledger.status().leases.single().id, now = 102)
        val again = ledger.claimAsPerson("android:P", "Sam", null, null, both, now = 103)
        ledger.claim("other")

        val late = ledger.ask("agent", lost = lost, now = 104)

        assertEquals(Triple(true, null, 2), Triple(late.late, late.notAsked, late.position))
        assertEquals("agent", ledger.takeRequest(again.id, now = 105)?.owner)
        ledger.hold("third", device = "Q")
        assertFailsWith<NotTakenOverException> { ledger.claim("agent", Ask("a test", lost), device = "Q") }
    }

    @Test
    fun `only the last holder that a person replaced goes in front`() = withLedger { ledger ->
        val first = ledger.hold("agent")
        ledger.release(first, now = 101)
        val second = ledger.hold("agent")

        assertFailsWith<NotHolderException> { ledger.ask("agent", lost = HolderKey(first.id, "wrong234")) }
        assertFailsWith<NotTakenOverException> { ledger.ask("agent", lost = first) }
        assertFailsWith<NotTakenOverException> { ledger.ask("agent", lost = second) }

        assertEquals(emptyList(), ledger.status().queue)
    }

    @Test
    fun `each request is told once, and the one who asked learns about it`() = withLedger { ledger ->
        val key = ledger.hold()
        assertNull(ledger.takeRequest(key.id, now = 105))
        val asked = ledger.ask("asker")

        assertEquals("asker", ledger.takeRequest(key.id, now = 106)?.owner)

        assertEquals(Event(106, "request_seen", "android:P", key.id, asked.ticket.id, "holder"), ledger.status().events.first())
        assertNull(ledger.takeRequest(key.id, now = 107))
        assertEquals(true, ledger.waiting(asked.ticket).request?.seen)
        assertNotNull(ledger.request(key, now = 107))
    }

    @Test
    fun `of two agents in one session only the one that used the key hears the request`() = withLedger { ledger ->
        val main = AgentRef("s1", null)
        val helper = AgentRef("s1", "helper")
        val key = ledger.hold()
        ledger.hold("other", device = "Q").let { ledger.takeRequests(main, listOf(it), now = 104) }
        val asked = ledger.ask("asker")
        val before = ledger.lease(key.id)

        listOf(main, helper, AgentRef("s2", "helper")).forEach { assertEquals(emptyList(), ledger.takeRequests(it, emptyList(), now = 105)) }
        assertEquals(emptyList(), ledger.takeRequests(main, listOf(HolderKey(key.id, "wrong234"), HolderKey(key.id, null), HolderKey(99, "wrong234")), now = 105))
        assertEquals(false, ledger.waiting(asked.ticket).request?.seen)

        assertEquals(listOf("asker"), ledger.takeRequests(helper, listOf(key), now = 106).map { it.owner })
        assertEquals(before, ledger.lease(key.id))
    }

    @Test
    fun `an agent that used the key once hears later requests at any command`() = withLedger { ledger ->
        val helper = AgentRef("s1", "helper")
        ledger.takeRequests(helper, listOf(ledger.hold()), now = 104)
        ledger.ask("asker")

        assertEquals(emptyList(), ledger.takeRequests(AgentRef("s1", null), emptyList(), now = 105))
        assertEquals(1, ledger.takeRequests(helper, emptyList(), now = 106).size)
        assertEquals(emptyList(), ledger.takeRequests(helper, emptyList(), now = 107))
    }

    @Test
    fun `a holder can stop its command to give the device back at once`() = withLedger { ledger ->
        listOf(false, true).forEach { releasedBefore ->
            val key = ledger.hold()
            val command = ledger.run(key)
            if (releasedBefore) ledger.release(key, now = 105)

            ledger.releaseNow(key, now = 106)

            assertEquals("released_now", ledger.lossOf(command))
            ledger.endCommand(command, "stopped", now = 107, stopped = true)
            assertNull(ledger.lease(key.id))
        }
        assertFailsWith<NotHolderException> { ledger.releaseNow(HolderKey(1, "wrong234"), now = 108) }
    }

    @Test
    fun `a holder that hands over during a takeover still learns who took the device`() = withLedger { ledger ->
        val key = ledger.hold()
        val command = ledger.run(key)
        ledger.takeOver(key.id, "me", "I need the phone", emptySet(), now = 105)

        ledger.releaseNow(key, now = 106)

        assertEquals("taken_over, I need the phone", ledger.lossOf(command))
        assertEquals(listOf("taken_over, I need the phone"), ledger.status().events.filter { it.type == "ending" }.map { it.detail })
    }

    @Test
    fun `a taken over agent can ask before the device has answered to the person`() = withLedger { ledger ->
        val lost = ledger.hold()
        ledger.takeOver(lost.id, "Sam", null, emptySet(), now = 101)

        assertEquals(TakenOver(lost.id, "android:P"), ledger.takenOver(lost))
        ledger.ask("holder", lost = lost, now = 102)

        assertEquals(listOf("Sam"), ledger.status().leases.map { it.owner })
        assertEquals(listOf("holder"), ledger.status().requests.map { it.owner })
        ledger.releaseAsPerson(2, now = 103)
        assertNull(ledger.takenOver(lost))
    }

    @Test
    fun `the home shows without the ledger whether an agent still has to hear a request`() = withLedger { ledger ->
        val helper = AgentRef("s1", "helper")
        val key = ledger.hold()
        ledger.takeRequests(helper, listOf(key), now = 104)
        assertFalse(ledger.home.hasNews())

        val asked = ledger.ask("asker")
        assertTrue(ledger.home.hasNews())
        ledger.takeRequests(AgentRef("s2", null), emptyList(), now = 105)
        assertTrue(ledger.home.hasNews())
        ledger.takeRequests(helper, emptyList(), now = 106)
        assertFalse(ledger.home.hasNews())

        ledger.cancel(asked.ticket, 107)
        val next = ledger.ask("next")
        assertTrue(ledger.home.hasNews())
        ledger.cancel(next.ticket, 108)
        ledger.takeRequests(AgentRef("s2", null), emptyList(), now = 109)
        assertFalse(ledger.home.hasNews())
    }
}
