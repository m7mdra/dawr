package dawr.core

import dawr.core.DeviceKind.ANDROID_EMU
import dawr.core.DeviceKind.ANDROID_REAL
import dawr.core.DeviceKind.DESKTOP
import dawr.core.DeviceKind.IOS_SIM
import dawr.core.DeviceState.OFFLINE
import dawr.core.DeviceState.ONLINE
import dawr.core.DeviceState.OUT_OF_SERVICE
import dawr.core.DeviceState.SHUTDOWN
import dawr.core.DeviceState.UNAUTHORIZED
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DeviceQueriesTest {
    @TempDir
    lateinit var temp: Path

    private class Fake(
        override val name: String,
        override val kinds: Set<DeviceKind>,
        private val available: Boolean = true,
        private val answer: () -> Discovery,
    ) : DeviceProvider {
        override fun isAvailable() = available
        override fun discover() = answer()
    }

    private val pixel = FoundDevice("android:avd:Pixel_7", ANDROID_EMU, "emulator-5554", "Pixel_7", "Android 16", 36, ONLINE)
    private val phone = FoundDevice("android:PHONE0001", ANDROID_REAL, "PHONE0001", "SM-G991B", "Android 14", 34, ONLINE)
    private val simulator = FoundDevice("ios:SIM1", IOS_SIM, "SIM1", "iPhone 17 Pro", "iOS 27.3", 27, ONLINE)

    private fun withLedger(block: (Ledger) -> Unit) = Ledger.open(DawrHome(temp)).use(block)

    private fun adb(vararg devices: FoundDevice, warnings: List<String> = emptyList(), unanswered: Set<String> = emptySet()) =
        Fake("adb", setOf(ANDROID_EMU, ANDROID_REAL)) { Discovery(devices.toList(), warnings, unanswered) }

    private fun simctl(vararg devices: FoundDevice) = Fake("simctl", setOf(IOS_SIM)) { Discovery(devices.toList()) }

    private fun Ledger.refresh(providers: List<DeviceProvider>, now: Long) =
        refreshDevices(providers, Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC)).warnings

    private fun Ledger.states() = listDevices().associate { it.device.id to it.device.state }

    private fun Ledger.execute(sql: String) = write { it.execute(sql) }

    @Test
    fun `found devices are stored with everything the sources said`() = withLedger { ledger ->
        assertEquals(emptyList(), ledger.refresh(listOf(adb(pixel, phone), simctl(simulator)), now = 100))

        assertEquals(
            listOf(
                Device("android:PHONE0001", ANDROID_REAL, "PHONE0001", "SM-G991B", "Android 14", ONLINE),
                Device("android:avd:Pixel_7", ANDROID_EMU, "emulator-5554", "Pixel_7", "Android 16", ONLINE),
                Device("ios:SIM1", IOS_SIM, "SIM1", "iPhone 17 Pro", "iOS 27.3", ONLINE),
            ),
            ledger.listDevices().map { it.device },
        )
        assertEquals(listOf(34 to 100L, 36 to 100L, 27 to 100L), ledger.read { db -> db.query("SELECT os_num, last_seen FROM devices ORDER BY id") { it.getInt(1) to it.getLong(2) } })
        assertEquals(emptyList(), ledger.status().events)
    }

    @Test
    fun `an emulator that moved to another port keeps its id`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(pixel)), now = 100)
        ledger.refresh(listOf(adb(pixel.copy(nativeId = "emulator-5556"))), now = 200)

        assertEquals(listOf("emulator-5556"), ledger.listDevices().map { it.device.nativeId })
    }

    @Test
    fun `a device that disappears is offline and the event log says so`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(pixel, phone), simctl(simulator)), now = 100)
        ledger.refresh(listOf(adb(pixel), simctl(simulator)), now = 200)
        ledger.refresh(listOf(adb(pixel), simctl(simulator)), now = 300)

        assertEquals(mapOf(phone.id to OFFLINE, pixel.id to ONLINE, simulator.id to ONLINE), ledger.states())
        assertEquals(listOf(Event(200, "device_state", phone.id, detail = "online to offline")), ledger.status().events)
        assertEquals(listOf(100L), ledger.read { db -> db.query("SELECT last_seen FROM devices WHERE id = ?", phone.id) { it.getLong(1) } })
    }

    @Test
    fun `an unknown name or OS keeps the last known one`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(phone)), now = 100)
        ledger.refresh(listOf(adb(phone.copy(name = null, os = null, osNum = null, state = UNAUTHORIZED))), now = 200)

        assertEquals(listOf(Device(phone.id, ANDROID_REAL, "PHONE0001", "SM-G991B", "Android 14", UNAUTHORIZED)), ledger.listDevices().map { it.device })
        assertEquals(listOf(34), ledger.read { db -> db.query("SELECT os_num FROM devices") { it.getInt(1) } })
    }

    @Test
    fun `a new device without a name is listed by its native id`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(phone.copy(name = null))), now = 100)

        assertEquals(listOf("PHONE0001"), ledger.listDevices().map { it.device.name })
    }

    @Test
    fun `a failing source changes no device and stops no other source`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(pixel, phone), simctl(simulator)), now = 100)
        val broken = Fake("adb", setOf(ANDROID_EMU, ANDROID_REAL)) { error("cannot\nconnect") }

        assertEquals(listOf("adb: cannot connect"), ledger.refresh(listOf(broken, simctl()), now = 200))
        assertEquals(mapOf(phone.id to ONLINE, pixel.id to ONLINE, simulator.id to OFFLINE), ledger.states())
    }

    @Test
    fun `a device that does not answer keeps its own state and holds back no other`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(pixel, phone)), now = 100)

        val warnings = ledger.refresh(listOf(adb(warnings = listOf("cannot identify PHONE0001"), unanswered = setOf("PHONE0001"))), now = 200)

        assertEquals(listOf("adb: cannot identify PHONE0001"), warnings)
        assertEquals(mapOf(phone.id to ONLINE, pixel.id to OFFLINE), ledger.states())
    }

    @Test
    fun `a phone that is not online keeps its row when only its cable serial is readable`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(phone.copy(nativeId = "CABLE1"))), now = 100)
        val locked = FoundDevice("android:CABLE1", ANDROID_REAL, "CABLE1", null, null, null, UNAUTHORIZED)
        ledger.refresh(listOf(adb(locked)), now = 200)

        assertEquals(listOf(Device(phone.id, ANDROID_REAL, "CABLE1", "SM-G991B", "Android 14", UNAUTHORIZED)), ledger.listDevices().map { it.device })
    }

    @Test
    fun `a phone on Wi-Fi stays online while its cable waits for approval`() = withLedger { ledger ->
        val cable = phone.copy(nativeId = "CABLE1")
        val wifi = phone.copy(nativeId = "10.0.0.5:5555")
        val locked = FoundDevice("android:CABLE1", ANDROID_REAL, "CABLE1", null, null, null, UNAUTHORIZED)
        ledger.refresh(listOf(adb(cable)), now = 100)

        listOf(200L, 300L, 400L).forEach { now ->
            ledger.refresh(listOf(adb(wifi, locked)), now)
            val device = ledger.listDevices().map { it.device }.single { it.id == phone.id }
            assertEquals("10.0.0.5:5555" to ONLINE, device.nativeId to device.state, "at $now")
        }
        assertEquals(emptyList(), ledger.status().events)
    }

    @Test
    fun `a phone first seen without approval keeps its later row`() = withLedger { ledger ->
        val locked = FoundDevice("android:CABLE1", ANDROID_REAL, "CABLE1", null, null, null, UNAUTHORIZED)
        ledger.refresh(listOf(adb(locked)), now = 100)
        ledger.refresh(listOf(adb(phone.copy(nativeId = "CABLE1"))), now = 200)
        ledger.refresh(listOf(adb(locked)), now = 300)

        assertEquals(mapOf("android:CABLE1" to OFFLINE, phone.id to UNAUTHORIZED), ledger.states())
    }

    @Test
    fun `an online phone never takes the row of another one that had its address`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(phone.copy(nativeId = "10.0.0.5:5555"))), now = 100)
        ledger.refresh(listOf(adb(phone.copy(id = "android:PHONE0002", nativeId = "10.0.0.5:5555"))), now = 200)

        assertEquals(mapOf(phone.id to OFFLINE, "android:PHONE0002" to ONLINE), ledger.states())
    }

    @Test
    fun `an emulator does not take the row of the one that used its port before`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(pixel)), now = 100)
        ledger.refresh(listOf(adb(pixel.copy(id = "android:avd:Tablet", name = "Tablet", state = OFFLINE))), now = 200)

        assertEquals(mapOf(pixel.id to OFFLINE, "android:avd:Tablet" to OFFLINE), ledger.states())
    }

    @Test
    fun `a source that this machine lacks is not asked and changes nothing`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(phone)), now = 100)
        val missing = Fake("adb", setOf(ANDROID_EMU, ANDROID_REAL), available = false) { error("asked") }

        assertEquals(emptyList(), ledger.refresh(listOf(missing), now = 200))
        assertEquals(mapOf(phone.id to ONLINE), ledger.states())
    }

    @Test
    fun `out of service survives a refresh, found or missing`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(pixel, phone)), now = 100)
        ledger.execute("UPDATE devices SET state = 'out_of_service'")
        ledger.refresh(listOf(adb(pixel)), now = 200)

        assertEquals(mapOf(phone.id to OUT_OF_SERVICE, pixel.id to OUT_OF_SERVICE), ledger.states())
        assertEquals(emptyList(), ledger.status().events)
    }

    @Test
    fun `sources are asked at the same time`() = withLedger { ledger ->
        val both = CyclicBarrier(2)
        val meet = { both.await(5, TimeUnit.SECONDS); Discovery(emptyList()) }

        assertEquals(emptyList(), ledger.refresh(listOf(Fake("adb", emptySet(), answer = meet), Fake("simctl", emptySet(), answer = meet)), now = 1))
    }

    @Test
    fun `a listed device shows its active lease only`() = withLedger { ledger ->
        ledger.refresh(listOf(adb(pixel, phone.copy(state = SHUTDOWN))), now = 100)
        ledger.execute("INSERT INTO leases(id, device_id, owner, owner_kind, granted_at, last_activity, ended_at) VALUES (1, '${phone.id}', 'old', 'agent', 1, 1, 2)")
        ledger.execute("INSERT INTO leases(id, device_id, owner, owner_kind, granted_at, last_activity) VALUES (2, '${pixel.id}', 'login-tests', 'agent', 3, 4)")

        assertEquals(listOf(phone.id to null, pixel.id to "login-tests"), ledger.listDevices().map { it.device.id to it.lease?.owner })
    }

    @Test
    fun `a device added by hand stays online through refreshes`() = withLedger { ledger ->
        val mac = ledger.addDevice("this-mac", DESKTOP, "Mac mini", now = 100)
        ledger.refresh(listOf(adb(), simctl()), now = 200)

        assertEquals(Device("manual:Mac mini", DESKTOP, "this-mac", "Mac mini", null, ONLINE), mac)
        assertEquals(listOf(mac), ledger.listDevices().map { it.device })
        assertEquals(listOf(Event(100, "device_added", mac.id)), ledger.status().events)
    }

    @Test
    fun `adding the same name again updates it and keeps it out of service`() = withLedger { ledger ->
        ledger.addDevice("this-mac", DESKTOP, "Mac mini", now = 100)
        ledger.execute("UPDATE devices SET state = 'out_of_service'")

        assertEquals(Device("manual:Mac mini", DESKTOP, "new-id", "Mac mini", null, OUT_OF_SERVICE), ledger.addDevice("new-id", DESKTOP, "Mac mini", now = 200))
    }

    @Test
    fun `one computer cannot be registered under two names`() = withLedger { ledger ->
        ledger.addDevice("this-mac", DESKTOP, "Mac mini", now = 100)

        val failure = assertFailsWith<NativeIdTakenException> { ledger.addDevice("This-Mac", DESKTOP, "Other name", now = 200) }

        assertEquals("This-Mac is already registered as manual:Mac mini.", failure.message)
        assertEquals(listOf("manual:Mac mini"), ledger.listDevices().map { it.device.id })
    }

    @Test
    fun `a kind that Dawr finds by itself cannot be added by hand`() = withLedger { ledger ->
        DeviceKind.entries.filter { it != DESKTOP }.forEach { kind ->
            assertFailsWith<IllegalArgumentException> { ledger.addDevice("PHONE0001", kind, "My phone", now = 100) }
        }
        assertEquals(emptyList(), ledger.listDevices())
    }
}
