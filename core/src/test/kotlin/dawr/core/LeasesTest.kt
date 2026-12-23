package dawr.core

import dawr.core.DeviceKind.ANDROID_EMU
import dawr.core.DeviceKind.ANDROID_REAL
import dawr.core.DeviceKind.DESKTOP
import dawr.core.DeviceKind.IOS_REAL
import dawr.core.DeviceKind.IOS_SIM
import dawr.core.DeviceState.OFFLINE
import dawr.core.DeviceState.ONLINE
import dawr.core.DeviceState.SHUTDOWN
import dawr.core.DeviceState.UNAUTHORIZED
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LeasesTest {
    @TempDir
    lateinit var temp: Path

    private fun withLedger(block: (Ledger) -> Unit) = Ledger.open(DawrHome(temp)).use(block)

    private fun Ledger.device(id: String, kind: DeviceKind, name: String, osNum: Int?, state: DeviceState) = write {
        it.execute(
            "INSERT INTO devices(id, kind, native_id, name, os_num, state, last_seen) VALUES (?, ?, ?, ?, ?, ?, 100)",
            id, kind.id, "native-$name", name, osNum, state.id,
        )
    }

    private fun Ledger.pixel() = device("android:avd:Pixel_7", ANDROID_EMU, "Pixel_7", 34, ONLINE)

    private fun Ledger.claim(want: Want = Want(), now: Long = 100, idle: Long = 60, answered: Set<String> = listDevices().map { it.device.id }.toSet()) =
        claim(ClaimRequest(want, "login-tests", "login", idle), answered, now)

    private fun Ledger.granted(want: Want = Want(), now: Long = 100, idle: Long = 60) = assertIs<ClaimResult.Granted>(claim(want, now, idle))

    private fun Ledger.events() = status().events.map { it.type }

    @Test
    fun `a claim takes the device, confirmed, and logs it`() = withLedger { ledger ->
        ledger.pixel()

        val granted = ledger.granted(now = 200)

        assertEquals("android:avd:Pixel_7", granted.device.id)
        assertEquals(60, granted.idleSecs)
        assertTrue(Regex("1-[a-z0-9]{8}").matches(granted.key.toString()), "${granted.key}")
        assertEquals(listOf(Lease(1, "android:avd:Pixel_7", "login-tests", "agent", "login", 200, 200, 60, ending = false, confirmed = true, running = false)), ledger.status().leases)
        assertEquals(listOf(Event(200, "granted", "android:avd:Pixel_7", 1, null, "login-tests", "login")), ledger.status().events)
        assertEquals(listOf(200L), ledger.read { db -> db.query("SELECT confirmed_at FROM leases") { it.getLong(1) } })
    }

    @Test
    fun `secrets differ and the ledger keeps only a hash`() = withLedger { ledger ->
        val keys = (1..50).map { ledger.device("android:$it", ANDROID_REAL, "P$it", 34, ONLINE); ledger.granted().key }

        assertEquals(50, keys.map { it.secret }.toSet().size)
        val hashes = ledger.read { db -> db.query("SELECT token_hash FROM leases") { it.getString(1) } }
        assertTrue(hashes.all { Regex("[0-9a-f]{64}").matches(it) })
        assertTrue(keys.none { key -> hashes.any { key.secret!! in it } })
    }

    @Test
    fun `a held device is busy and the holder is named`() = withLedger { ledger ->
        ledger.pixel()
        ledger.granted()

        val busy = assertIs<ClaimResult.Busy>(ledger.claim())

        assertEquals(listOf("android:avd:Pixel_7" to "login-tests"), busy.held.map { it.device.id to it.lease?.owner })
        assertEquals(1, ledger.status().leases.size)
    }

    @Test
    fun `free devices go in id order, and running ones before shut-down ones`() = withLedger { ledger ->
        ledger.device("android:a", ANDROID_EMU, "A", null, SHUTDOWN)
        ledger.device("android:c", ANDROID_REAL, "C", 34, ONLINE)
        ledger.device("android:b", ANDROID_REAL, "B", 34, ONLINE)

        assertEquals(listOf("android:b", "android:c", "android:a"), List(3) { ledger.granted().device.id })
    }

    @Test
    fun `filters pick by platform, kind, name and OS`() = withLedger { ledger ->
        ledger.device("android:PHONE", ANDROID_REAL, "Galaxy", 34, ONLINE)
        ledger.device("android:avd:Pixel_7", ANDROID_EMU, "Pixel_7", 36, ONLINE)
        ledger.device("android:avd:Pixel_7_Pro", ANDROID_EMU, "Pixel_7_Pro", null, SHUTDOWN)
        ledger.device("ios:REAL", IOS_REAL, "Test iPhone", 27, ONLINE)
        ledger.device("ios:SIM", IOS_SIM, "iPhone 17", 26, ONLINE)
        ledger.device("manual:Mac", DESKTOP, "Mac", null, ONLINE)

        fun first(want: Want): String? = (ledger.claim(want) as? ClaimResult.Granted)?.let { ledger.release(it.key, 100); it.device.id }

        assertEquals("ios:REAL", first(Want(platform = "ios")))
        assertEquals("manual:Mac", first(Want(platform = "desktop")))
        assertEquals("android:avd:Pixel_7", first(Want(kind = WantedKind.EMULATOR)))
        assertEquals("ios:REAL", first(Want(platform = "ios", kind = WantedKind.REAL)))
        assertEquals("ios:SIM", first(Want(kind = WantedKind.SIM)))
        assertEquals("ios:SIM", first(Want(device = "iphone 1")))
        assertEquals("android:avd:Pixel_7_Pro", first(Want(device = "7_pro")))
        assertEquals("android:PHONE", first(Want(device = "native-galaxy")))
        assertEquals("android:avd:Pixel_7", first(Want(platform = "android", minOs = 35)))
        assertNull(first(Want(platform = "android", minOs = 37)))
        assertNull(first(Want(platform = "ios", kind = WantedKind.EMULATOR)))
    }

    @Test
    fun `a full name wins over a part, even when that device is held`() = withLedger { ledger ->
        ledger.device("android:avd:Pixel_7", ANDROID_EMU, "Pixel_7", 36, ONLINE)
        ledger.device("android:avd:A_Pixel_7", ANDROID_EMU, "A_Pixel_7", 36, ONLINE)

        assertEquals("android:avd:Pixel_7", ledger.granted(Want(device = "pixel_7")).device.id)
        assertIs<ClaimResult.Busy>(ledger.claim(Want(device = "Pixel_7")))
    }

    @Test
    fun `devices that cannot be used are no match, and are named`() = withLedger { ledger ->
        ledger.device("android:a", ANDROID_REAL, "A", 34, OFFLINE)
        ledger.device("android:b", ANDROID_REAL, "B", 34, UNAUTHORIZED)
        ledger.device("android:c", ANDROID_REAL, "C", 34, DeviceState.OUT_OF_SERVICE)

        assertEquals(listOf("android:a", "android:b", "android:c"), assertIs<ClaimResult.NoMatch>(ledger.claim()).unusable.map { it.id })
        assertEquals(emptyList(), assertIs<ClaimResult.NoMatch>(ledger.claim(Want(platform = "ios"))).unusable)
    }

    @Test
    fun `a device that did not answer the last look cannot be claimed, but a computer added by hand can`() = withLedger { ledger ->
        ledger.device("android:old", ANDROID_REAL, "Old", 34, ONLINE)
        assertEquals(listOf("android:old"), assertIs<ClaimResult.NoMatch>(ledger.claim(answered = setOf("android:new"))).unusable.map { it.id })

        ledger.device("manual:Mac", DESKTOP, "Mac", null, ONLINE)
        assertEquals("manual:Mac", assertIs<ClaimResult.Granted>(ledger.claim(answered = emptySet())).device.id)
    }

    @Test
    fun `a held device that went offline is busy, not missing`() = withLedger { ledger ->
        ledger.pixel()
        ledger.granted()
        ledger.write { it.execute("UPDATE devices SET state = 'offline'") }

        assertIs<ClaimResult.Busy>(ledger.claim())
    }

    @Test
    fun `release ends the lease and frees the device`() = withLedger { ledger ->
        ledger.pixel()
        val first = ledger.granted()

        ledger.release(first.key, now = 130)

        assertEquals(emptyList(), ledger.status().leases)
        assertEquals(listOf(Triple(130L, "released", "login-tests")), ledger.status().events.take(1).map { Triple(it.ts, it.type, it.owner) })
        assertEquals(2, ledger.granted().key.id)
    }

    @Test
    fun `renew resets the idle timer`() = withLedger { ledger ->
        ledger.pixel()
        val key = ledger.granted(now = 100, idle = 60).key

        assertEquals(150, ledger.renew(key, now = 150).lastActivity)
        assertEquals(Event(150, "renewed", "android:avd:Pixel_7", 1, null, "login-tests"), ledger.status().events.first())
        ledger.reap(now = 209)
        assertEquals(1, ledger.status().leases.size)
        ledger.reap(now = 210)

        assertEquals(emptyList(), ledger.status().leases)
        assertEquals(listOf("idle_expired", "renewed", "granted"), ledger.events())
    }

    @Test
    fun `an idle lease ends once, and leases without an idle timeout stay`() = withLedger { ledger ->
        ledger.pixel()
        ledger.device("android:human", ANDROID_REAL, "H", 34, ONLINE)
        ledger.granted(Want(device = "Pixel_7"))
        ledger.write { it.execute("INSERT INTO leases(device_id, owner, owner_kind, granted_at, confirmed_at, last_activity) VALUES ('android:human', 'me', 'human', 1, 1, 1)") }

        ledger.reap(now = 160)
        ledger.reap(now = 500)

        assertEquals(listOf("me"), ledger.status().leases.map { it.owner })
        assertEquals(listOf(Event(160, "idle_expired", "android:avd:Pixel_7", 1, null, "login-tests")), ledger.status().events.take(1))
        assertEquals(listOf(160L to "idle_expired"), ledger.read { db -> db.query("SELECT ended_at, end_reason FROM leases WHERE id = 1") { it.getLong(1) to it.getString(2) } })
    }

    @Test
    fun `claim, renew and release never act on a lease that is already past its timeout`() = withLedger { ledger ->
        ledger.pixel()
        val first = ledger.granted(now = 100, idle = 60).key

        assertEquals("Lease 1 has ended: idle_expired.", assertFailsWith<UnknownLeaseException> { ledger.renew(first, now = 160) }.message)
        assertFailsWith<UnknownLeaseException> { ledger.release(first, now = 161) }
        val second = ledger.granted(now = 170, idle = 60).key
        assertEquals(3, ledger.granted(now = 230, idle = 60).key.id)
        assertFailsWith<UnknownLeaseException> { ledger.renew(second, now = 230) }
        assertEquals(listOf("granted", "idle_expired", "granted", "idle_expired", "granted"), ledger.events())
    }

    @Test
    fun `a missing or wrong suffix is refused and the lease stays`() = withLedger { ledger ->
        ledger.pixel()
        val key = ledger.granted().key
        val before = ledger.status()

        listOf(null, "", "wrong234", key.secret!!.dropLast(1), key.secret.uppercase(), key.secret + "a").forEach { secret ->
            assertFailsWith<NotHolderException>("$secret") { ledger.renew(HolderKey(1, secret), now = 110) }
            assertFailsWith<NotHolderException>("$secret") { ledger.release(HolderKey(1, secret), now = 110) }
        }

        assertEquals(before, ledger.status())
    }

    @Test
    fun `a suffix opens only its own lease, and a lease without a hash opens for none`() = withLedger { ledger ->
        ledger.pixel()
        ledger.device("android:b", ANDROID_REAL, "B", 34, ONLINE)
        val first = ledger.granted().key
        val second = ledger.granted().key
        ledger.device("android:c", ANDROID_REAL, "C", 34, ONLINE)
        ledger.write { it.execute("INSERT INTO leases(id, device_id, owner, owner_kind, granted_at, confirmed_at, last_activity) VALUES (9, 'android:c', 'me', 'human', 1, 1, 1)") }

        assertFailsWith<NotHolderException> { ledger.release(HolderKey(second.id, first.secret), now = 110) }
        assertFailsWith<NotHolderException> { ledger.release(HolderKey(9, first.secret), now = 110) }
        assertFailsWith<NotHolderException> { ledger.release(HolderKey(9, null), now = 110) }
        assertEquals(3, ledger.status().leases.size)
    }

    @Test
    fun `an unknown or ended lease says so to its holder only`() = withLedger { ledger ->
        ledger.pixel()
        val key = ledger.granted().key
        ledger.release(key, now = 110)

        assertEquals("There is no lease 99.", assertFailsWith<UnknownLeaseException> { ledger.renew(HolderKey(99, "abc"), now = 120) }.message)
        assertEquals("Lease 1 has ended: released.", assertFailsWith<UnknownLeaseException> { ledger.release(key, now = 120) }.message)
        assertFailsWith<NotHolderException> { ledger.release(HolderKey(1, "wrong234"), now = 120) }
    }

    @Test
    fun `lease ids parse with and without a suffix`() {
        assertEquals<Pair<Long, String?>?>(7L to "k3f9x2mq", HolderKey.parse("7-k3f9x2mq")?.let { it.id to it.secret })
        assertEquals<Pair<Long, String?>?>(7L to null, HolderKey.parse("7")?.let { it.id to it.secret })
        listOf("", "x", "-7", "7 8", "7-a-b", "99999999999999999999").forEach { assertNull(HolderKey.parse(it), it) }
    }

    @Test
    fun `parallel claims for one device give exactly one lease`() {
        val count = 10
        Ledger.open(DawrHome(temp)).use { it.pixel() }
        Executors.newFixedThreadPool(count).use { pool ->
            repeat(40) { round ->
                val barrier = CyclicBarrier(count)
                val results = List(count) {
                    pool.submit(Callable { Ledger.open(DawrHome(temp)).use { ledger -> barrier.await(); ledger.claim() } })
                }.map { it.get() }

                val granted = results.filterIsInstance<ClaimResult.Granted>()
                assertEquals(1, granted.size, "round $round")
                assertEquals(count - 1, results.filterIsInstance<ClaimResult.Busy>().size, "round $round")
                Ledger.open(DawrHome(temp)).use { it.release(granted.single().key, now = 100) }
            }
        }
    }
}
