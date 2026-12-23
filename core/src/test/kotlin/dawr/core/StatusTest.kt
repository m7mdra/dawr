package dawr.core

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class StatusTest {
    @TempDir
    lateinit var temp: Path

    private fun <T> withLedger(block: (Ledger) -> T): T = Ledger.open(DawrHome(temp)).use(block)

    @Test
    fun `an empty ledger has an empty status`() {
        assertEquals(Status(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()), withLedger { it.status() })
    }

    @Test
    fun `devices show with their active lease and ended leases are left out`() = withLedger { ledger ->
        ledger.write {
            it.execute("INSERT INTO devices(id, kind, native_id, name, os, state, last_seen) VALUES ('android:avd:Pixel_7', 'android_emu', 'emulator-5554', 'Pixel_7', 'Android 14', 'online', 5)")
            it.execute("INSERT INTO leases(id, device_id, owner, owner_kind, granted_at, last_activity, ended_at) VALUES (1, 'android:avd:Pixel_7', 'old', 'agent', 1, 1, 2)")
            it.execute("INSERT INTO leases(id, device_id, owner, owner_kind, purpose, granted_at, last_activity, idle_secs) VALUES (2, 'android:avd:Pixel_7', 'login-tests', 'agent', 'login', 3, 4, 1800)")
        }

        val status = ledger.status()

        assertEquals(listOf(Device("android:avd:Pixel_7", DeviceKind.ANDROID_EMU, "emulator-5554", "Pixel_7", "Android 14", DeviceState.ONLINE)), status.devices)
        assertEquals(listOf(Lease(2, "android:avd:Pixel_7", "login-tests", "agent", "login", grantedAt = 3, lastActivity = 4, idleSecs = 1800, ending = false, confirmed = false, running = false)), status.leases)
    }

    @Test
    fun `waiting tickets come by priority and then by id`() = withLedger { ledger ->
        ledger.write {
            for ((id, priority, state) in listOf(Triple(1, 0, "waiting"), Triple(2, 0, "cancelled"), Triple(3, 5, "waiting"), Triple(4, 0, "waiting"))) {
                it.execute("INSERT INTO tickets(id, owner, owner_kind, want, priority, created_at, token_hash, status) VALUES (?, 'a', 'agent', '{}', ?, 1, 'h', ?)", id, priority, state)
            }
        }

        assertEquals(listOf(3L, 1L, 4L), ledger.status().queue.map { it.id })
    }

    @Test
    fun `events come newest first and stop at the limit`() = withLedger { ledger ->
        ledger.write { db ->
            repeat(3) { db.record(Event(ts = 10L + it, type = "granted", leaseId = it + 1L)) }
        }

        val events = ledger.status(eventLimit = 2).events

        assertEquals(listOf(3L, 2L), events.map { it.leaseId })
        assertEquals(Event(ts = 12, type = "granted", leaseId = 3), events.first())
    }
}
