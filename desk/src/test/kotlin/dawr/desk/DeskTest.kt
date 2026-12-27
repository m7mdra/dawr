package dawr.desk

import dawr.core.Ask
import dawr.core.ClaimRequest
import dawr.core.ClaimResult
import dawr.core.DawrHome
import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import dawr.core.HolderKey
import dawr.core.Lease
import dawr.core.Ledger
import dawr.core.ProcessRef
import dawr.core.Want
import dawr.core.claim
import dawr.core.endCommand
import dawr.core.reap
import dawr.core.release
import dawr.core.startCommand
import dawr.core.status
import kotlinx.coroutines.channels.Channel
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.createFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.moveTo
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DeskTest {
    @TempDir
    lateinit var temp: Path

    private val home get() = DawrHome(temp.resolve("home"))
    private var now = 1_000L

    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId) = this
        override fun instant(): Instant = Instant.ofEpochSecond(now)
    }

    private class Phones(vararg names: String, var state: DeviceState = DeviceState.ONLINE, var warnings: List<String> = emptyList()) : DeviceProvider {
        private val names = names.toList()
        var looks = 0
        override val name = "adb"
        override val kinds = setOf(DeviceKind.ANDROID_REAL)
        override fun isAvailable() = true
        override fun discover(): Discovery {
            looks++
            return Discovery(names.map { FoundDevice("android:$it", DeviceKind.ANDROID_REAL, it, it, "Android 14", 34, state) }, warnings)
        }
    }

    private fun desk(phones: DeviceProvider = Phones("one"), inTerminal: Boolean = false) = Desk(home, listOf(phones), clock, "Sam", inTerminal)

    private fun <T> ledger(block: (Ledger) -> T) = Ledger.open(home).use(block)

    private fun agent(owner: String, queue: Boolean = false, idle: Long = 60) =
        ledger { it.claim(ClaimRequest(Want(), owner, null, idle), setOf("android:one"), now, queue) }

    private fun hold(owner: String = "agent"): HolderKey = assertIs<ClaimResult.Granted>(agent(owner)).key

    @Test
    fun `a device is cleared before a person gets it`() {
        var cleared = 0
        val phones = object : DeviceProvider by Phones("one") {
            override fun clear(device: Device, since: Instant) = listOf("monkey").also { cleared++ }
        }
        val desk = desk(phones)
        desk.look()
        val key = hold()
        ledger { it.endCommand(it.startCommand(key, "test", now) { ProcessRef(999_999, System.currentTimeMillis()) }, "exit 0", now) }

        desk.perform(Action.TakeOver(key.id, null))

        assertEquals(1, cleared)
    }

    @Test
    fun `it reads as many events as the screen wants`() {
        val desk = desk()
        desk.look()
        repeat(3) { desk.perform(Action.OutOfService("android:one")); desk.perform(Action.Restore("android:one")) }
        val all = desk.state.value.board?.events.orEmpty()

        desk.eventLimit = 4
        desk.refresh()

        assertTrue(all.size > 4)
        assertEquals(all.take(4), desk.state.value.board?.events)
    }

    @Test
    fun `the window goes on while a device that hangs is cleared`() {
        val inside = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val phones = object : DeviceProvider by Phones("one", "two") {
            override fun clear(device: Device, since: Instant): List<String> {
                if (device.name == "one") { inside.countDown(); goOn.await(30, TimeUnit.SECONDS) }
                return emptyList()
            }
        }
        val desk = desk(phones)
        desk.look()
        fun lease(device: String, idle: Long) = ledger { it.claim(ClaimRequest(Want(device = device), "agent", null, idle), setOf("android:one", "android:two"), now) }.let { assertIs<ClaimResult.Granted>(it).key }
        val other = lease("two", idle = 1_000)
        val key = lease("one", idle = 60)
        ledger { it.endCommand(it.startCommand(key, "test", now) { ProcessRef(999_999, System.currentTimeMillis()) }, "exit 0", now) }
        now += 100
        val slow = thread { desk.refresh() }
        try {
            assertTrue(inside.await(10, TimeUnit.SECONDS))

            val action = thread { desk.perform(Action.TakeOver(other.id, null)) }
            action.join(3_000)

            assertFalse(action.isAlive)
            assertEquals(null, desk.state.value.board?.cards?.first { it.device.name == "two" }?.lease)
            assertEquals(listOf("Sam"), desk.state.value.board?.queue?.map { it.owner })
        } finally {
            goOn.countDown()
            slow.join()
        }
    }

    private fun Desk.lease(): Lease? = assertNotNull(state.value.board).cards.single().lease

    private fun <T> Channel<T>.all() = generateSequence { tryReceive().getOrNull() }.toList()

    @Test
    fun `every action in a terminal leaves its own event, and one in the app does not`() {
        val terminal = desk(inTerminal = true)
        terminal.look()
        terminal.perform(Action.Claim("android:one", null))
        terminal.perform(Action.Release(1))
        terminal.perform(Action.Release(1))
        desk().apply { look() }.perform(Action.Claim("android:one", null))

        val events = ledger { it.status().events }.filter { it.type == "used_dawr_ui" }
        assertEquals(listOf("claim" to 1L, "release" to 1L), events.reversed().map { it.detail to it.leaseId })
        assertTrue(events.all { it.owner == "Sam" && it.deviceId == "android:one" })
        assertEquals(listOf("Lease 1 has ended."), terminal.refusals.all())
    }

    @Test
    fun `shows what the ledger holds`() {
        val desk = desk(Phones("one", warnings = listOf("cannot read X")))
        assertEquals(DeskState(), desk.state.value)

        desk.look()
        hold()
        desk.refresh()

        assertEquals("agent", desk.lease()?.owner)
        assertEquals(1_000, desk.state.value.now)
        assertEquals(listOf("adb: cannot read X"), desk.state.value.warnings)
        assertEquals(null, desk.state.value.problem)
    }

    @Test
    fun `an idle lease ends and its device goes to the next ticket without a command`() {
        val desk = desk()
        desk.look()
        agent("agent", idle = 4)
        agent("next", queue = true)
        desk.refresh()
        now += 4
        assertFalse(desk.wantsLook(watched = true))

        desk.refresh()
        assertEquals(null, desk.lease())
        assertTrue(desk.wantsLook(watched = false))
        desk.look()

        assertEquals("next", desk.lease()?.owner)
        assertEquals(emptyList(), desk.state.value.board?.queue)
    }

    @Test
    fun `each action changes the ledger and shows at once`() {
        val desk = desk()
        desk.look()

        desk.perform(Action.Claim("android:one", 3_600))
        assertEquals("Sam" to 4_600L, desk.lease()?.let { it.owner to it.expiresAt })
        desk.perform(Action.Release(1))
        assertEquals(null, desk.lease())

        hold("a")
        desk.perform(Action.Revoke(2, "needed"))
        assertEquals("revoked" to "needed", desk.state.value.board?.events?.first()?.let { it.type to it.detail })

        hold("a")
        desk.perform(Action.TakeOver(3, "a demo"))
        assertEquals("Sam", desk.lease()?.owner)
        desk.perform(Action.Release(4))

        desk.perform(Action.OutOfService("android:one"))
        assertEquals(DeviceState.OUT_OF_SERVICE, desk.state.value.board?.cards?.single()?.device?.state)
        desk.perform(Action.Restore("android:one"))
        desk.look()
        assertEquals(DeviceState.ONLINE, desk.state.value.board?.cards?.single()?.device?.state)

        hold("a")
        agent("b", queue = true)
        agent("c", queue = true)
        desk.perform(Action.Queue("android:one"))
        desk.perform(Action.Front(4))
        desk.perform(Action.Cancel(2))
        assertEquals(listOf("Sam", "c"), desk.state.value.board?.queue?.map { it.owner })
        assertEquals(emptyList(), desk.refusals.all())
    }

    @Test
    fun `says why an action was refused`() {
        val desk = desk()
        desk.look()
        val key = hold()
        desk.refresh()
        ledger { it.release(key, now) }

        desk.perform(Action.Revoke(key.id, null))

        assertEquals(listOf("Lease 1 has ended."), desk.refusals.all())
        assertEquals(null, desk.lease())
    }

    @Test
    fun `an unreadable ledger shows as a problem until it can be read again`() {
        val desk = desk()
        home.root.createFile()

        desk.refresh()
        desk.look()
        desk.perform(Action.Claim("android:one", null))

        assertContains(assertNotNull(desk.state.value.problem), "a file with that name exists")
        assertContains(desk.refusals.all().single(), "a file with that name exists")
        home.root.deleteExisting()
        desk.look()
        assertEquals(null, desk.state.value.problem)
        assertEquals(1, desk.state.value.board?.cards?.size)
    }

    @Test
    fun `tells the person when their ticket has a device`() {
        val desk = desk()
        desk.look()
        val key = hold()
        desk.perform(Action.Queue("android:one"))
        assertEquals(emptyList(), desk.news.all())
        ledger { it.release(key, now) }

        desk.look()

        assertEquals(listOf("one is yours"), desk.news.all().map { it.title })
        desk.refresh()
        desk.perform(Action.Release(2))
        desk.perform(Action.Claim("android:one", null))
        assertEquals(emptyList(), desk.news.all())
    }

    private fun ask(reason: String) =
        ledger { it.claim(ClaimRequest(Want(device = "android:one"), "asker", null, 60), setOf("android:one"), now, queue = true, ask = Ask(reason)) }

    @Test
    fun `a person hears once who asks for their device, and answers`() {
        val desk = desk()
        desk.look()
        desk.perform(Action.Claim("android:one", null))
        ask("one short test")

        desk.refresh()

        assertEquals(listOf(News("asker asks for one", "one short test")), desk.news.all())
        assertEquals(listOf(true), ledger { it.status() }.requests.map { it.seen })
        assertEquals("one short test", desk.state.value.board?.cards?.single()?.request?.reason)
        desk.refresh()
        assertEquals(emptyList(), desk.news.all())

        desk.perform(Action.Decline(1, "ten more minutes"))
        assertEquals(null, desk.state.value.board?.cards?.single()?.request)
        assertEquals("declined" to "ten more minutes", desk.state.value.board?.events?.first()?.let { it.type to it.detail })
        assertEquals("Sam", desk.lease()?.owner)
        assertEquals(emptyList(), desk.refusals.all())
    }

    @Test
    fun `a request to an agent stays unseen in the app`() {
        val desk = desk()
        desk.look()
        hold()
        ask("one short test")

        desk.refresh()

        assertEquals(emptyList(), desk.news.all())
        assertEquals(listOf(false), ledger { it.status() }.requests.map { it.seen })
    }

    @Test
    fun `looks often only while someone watches or waits`() {
        val phones = Phones("one")
        val desk = desk(phones)
        assertTrue(desk.wantsLook(watched = false))
        desk.look()

        assertFalse(desk.wantsLook(watched = true))
        now += 5
        assertTrue(desk.wantsLook(watched = true))
        assertFalse(desk.wantsLook(watched = false))
        hold()
        agent("next", queue = true)
        desk.refresh()
        assertTrue(desk.wantsLook(watched = false))
        desk.look()
        assertFalse(desk.wantsLook(watched = true))
        desk.perform(Action.Cancel(1))
        desk.look()
        now += 59
        assertFalse(desk.wantsLook(watched = false))
        now += 1
        assertTrue(desk.wantsLook(watched = false))
        assertEquals(3, phones.looks)
    }

    @Test
    fun `a look that fails gives no device away`() {
        val phones = object : DeviceProvider by Phones("one") {
            var broken = false
            override fun discover() = if (broken) error("adb is gone") else Phones("one").discover()
        }
        val desk = desk(phones)
        desk.look()
        phones.broken = true
        now += 5
        desk.look()

        desk.perform(Action.Claim("android:one", null))

        assertEquals(listOf("adb: adb is gone"), desk.state.value.warnings)
        assertEquals(listOf("one did not answer the last look."), desk.refusals.all())
    }

    @Test
    fun `a claim waits for the look that runs and takes its answer`() {
        val phones = Phones("one")
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val slow = object : DeviceProvider by phones {
            var waits = false
            override fun discover(): Discovery {
                if (waits) started.countDown().also { finish.await() }
                return phones.discover()
            }
        }
        val desk = desk(slow)
        desk.look()
        phones.state = DeviceState.OFFLINE
        slow.waits = true
        val look = thread { desk.look() }
        started.await()

        val claim = thread { desk.perform(Action.Claim("android:one", null)) }
        claim.join(300)
        val waited = claim.isAlive
        desk.refresh()
        val claiming = desk.state.value.claiming
        finish.countDown()
        listOf(look, claim).forEach(Thread::join)

        assertTrue(waited)
        assertEquals(setOf("android:one"), claiming)
        assertEquals(emptySet(), desk.state.value.claiming)
        assertEquals(2, phones.looks)
        assertEquals(listOf("one is offline."), desk.refusals.all())
        assertEquals(null, desk.lease())
    }

    @Test
    fun `an old answer gives no device away`() {
        val phones = Phones("one")
        val desk = desk(phones)
        desk.look()
        val lease = hold().id
        agent("next", queue = true)
        now += 10
        desk.refresh()
        phones.state = DeviceState.OFFLINE
        now += 1

        desk.perform(Action.TakeOver(lease, null))

        assertEquals(null, desk.lease())
        assertEquals(listOf("Sam", "next"), desk.state.value.board?.queue?.map { it.owner })
        assertTrue(desk.wantsLook(watched = false))
        phones.state = DeviceState.ONLINE
        desk.look()
        assertEquals("Sam", desk.lease()?.owner)
    }

    @Test
    fun `a claim looks again when the last answer is old`() {
        val phones = Phones("one")
        val desk = desk(phones)
        desk.look()
        now += 10
        desk.perform(Action.Claim("android:one", null))
        assertEquals(1, phones.looks)
        desk.perform(Action.Release(1))
        phones.state = DeviceState.OFFLINE
        now += 1

        desk.perform(Action.Claim("android:one", null))

        assertEquals(2, phones.looks)
        assertEquals(listOf("one is offline."), desk.refusals.all())
    }

    @Test
    fun `a look that cannot use the ledger gives no device away`() {
        val desk = desk()
        desk.look()
        val away = home.root.moveTo(temp.resolve("away"))
        home.root.createFile()
        desk.look()
        home.root.deleteExisting()
        away.moveTo(home.root)

        desk.perform(Action.Queue("android:one"))

        assertEquals(null, desk.lease())
        desk.look()
        assertEquals("Sam", desk.lease()?.owner)
    }

    @Test
    fun `two desks and many agents share one ledger`() {
        val desks = List(2) { desk(Phones("one")) }
        desks.first().look()

        Executors.newFixedThreadPool(6).use { pool ->
            val apps = desks.map { desk -> pool.submit(Callable { repeat(40) { desk.refresh(); desk.look() } }) }
            val agents = List(4) { name ->
                pool.submit(Callable {
                    repeat(40) {
                        val got = agent("agent$name")
                        if (got is ClaimResult.Granted) ledger { it.reap(now); it.release(got.key, now) }
                    }
                })
            }
            (apps + agents).forEach { it.get() }
        }

        assertEquals(listOf(null, null), desks.map { it.state.value.problem })
        desks.first().refresh()
        assertEquals(null, desks.first().lease())
    }
}
