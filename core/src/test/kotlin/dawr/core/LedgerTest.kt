package dawr.core

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.SQLException
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LedgerTest {
    @TempDir
    lateinit var temp: Path

    private fun open() = Ledger.open(DawrHome(temp.resolve("home")))

    private fun Ledger.addDevice(id: String) = write {
        it.execute("INSERT INTO devices(id, kind, native_id, name, state, last_seen) VALUES (?, 'desktop', ?, ?, 'online', 1)", id, id, id)
    }

    private fun Ledger.addLease(deviceId: String) = write {
        it.execute("INSERT INTO leases(device_id, owner, owner_kind, granted_at, last_activity) VALUES (?, 'a', 'agent', 1, 1)", deviceId)
    }

    @Test
    fun `a new ledger has every table of the plan`() {
        val tables = open().use { ledger ->
            ledger.read { db ->
                db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name") { it.getString(1) }
            }
        }
        assertEquals(listOf("devices", "events", "execs", "leases", "requests", "tickets"), tables)
    }

    @Test
    fun `opening again keeps the data and does not migrate twice`() {
        open().use { it.addDevice("manual:mac") }

        val devices = open().use { ledger -> ledger.read { db -> db.query("SELECT id FROM devices") { it.getString(1) } } }

        assertEquals(listOf("manual:mac"), devices)
    }

    @Test
    fun `parallel first opens all succeed`() {
        val count = 12
        Executors.newFixedThreadPool(count).use { pool ->
            repeat(60) { round ->
                val home = DawrHome(temp.resolve("round$round"))
                val barrier = CyclicBarrier(count)
                val opens = List(count) {
                    pool.submit(Callable {
                        barrier.await()
                        Ledger.open(home).use { ledger -> ledger.read { db -> db.query("SELECT count(*) FROM leases") { it.getInt(1) } } }
                    })
                }
                assertEquals(List(count) { listOf(0) }, opens.map { it.get() })
            }
        }
    }

    @Test
    fun `a ledger from a newer version is refused`() {
        open().use { ledger -> ledger.write { it.execute("PRAGMA user_version = 999") } }

        val error = assertFailsWith<LedgerTooNewException> { open() }

        assertTrue("999" in error.message.orEmpty())
    }

    @Test
    fun `a device cannot have two active leases`() {
        open().use { ledger ->
            ledger.addDevice("manual:mac")
            ledger.addLease("manual:mac")

            assertFailsWith<SQLException> { ledger.addLease("manual:mac") }
        }
    }

    @Test
    fun `an ended lease frees the device`() {
        open().use { ledger ->
            ledger.addDevice("manual:mac")
            ledger.addLease("manual:mac")
            ledger.write { it.execute("UPDATE leases SET ended_at = 2") }

            ledger.addLease("manual:mac")

            assertEquals(listOf(2), ledger.read { db -> db.query("SELECT count(*) FROM leases") { it.getInt(1) } })
        }
    }

    @Test
    fun `a lease needs a known device`() {
        open().use { ledger -> assertFailsWith<SQLException> { ledger.addLease("manual:ghost") } }
    }

    @Test
    fun `a failed write leaves nothing behind`() {
        open().use { ledger ->
            assertFailsWith<IllegalStateException> {
                ledger.write {
                    it.execute("INSERT INTO events(ts, type) VALUES (1, 'x')")
                    error("stop")
                }
            }

            assertEquals(listOf(0), ledger.read { db -> db.query("SELECT count(*) FROM events") { it.getInt(1) } })
        }
    }

    @Test
    fun `the ledger runs in WAL mode`() {
        assertEquals(listOf("wal"), open().use { ledger -> ledger.read { db -> db.query("PRAGMA journal_mode") { it.getString(1) } } })
    }
}
