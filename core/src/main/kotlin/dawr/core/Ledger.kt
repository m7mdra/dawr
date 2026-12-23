package dawr.core

import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import java.io.IOException
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/** The SQLite file that holds devices, leases, tickets and events. The [providers] clear a device before its lease ends. */
class Ledger private constructor(
    internal val home: DawrHome,
    internal val providers: List<DeviceProvider>,
    private val connection: Connection,
) : AutoCloseable {

    /** Runs [block] in a `BEGIN IMMEDIATE` transaction and rolls back if it throws. */
    internal fun <T> write(block: (Connection) -> T): T = transaction("BEGIN IMMEDIATE", block)

    /** Runs [block] on one consistent snapshot. */
    internal fun <T> read(block: (Connection) -> T): T = transaction("BEGIN", block)

    private fun <T> transaction(begin: String, block: (Connection) -> T): T {
        connection.execute(begin)
        try {
            return block(connection).also { connection.execute("COMMIT") }
        } catch (failure: Throwable) {
            runCatching { connection.execute("ROLLBACK") }.onFailure(failure::addSuppressed)
            throw failure
        }
    }

    override fun close() = connection.close()

    companion object {
        private const val BUSY_TIMEOUT_MS = 5_000
        private const val WAL_RETRY_MS = 5L

        fun open(home: DawrHome, providers: List<DeviceProvider> = emptyList()): Ledger {
            val config = SQLiteConfig().apply {
                busyTimeout = BUSY_TIMEOUT_MS
                enforceForeignKeys(true)
            }
            val connection = connect(home.create(), config)
            try {
                turnOnWal(connection)
                val ledger = Ledger(home, providers, connection)
                if (!Migrations.isCurrent(connection)) ledger.write(Migrations::apply)
                return ledger
            } catch (failure: Throwable) {
                connection.close()
                throw failure
            }
        }

        private fun connect(home: DawrHome, config: SQLiteConfig): Connection =
            try {
                DriverManager.getConnection("jdbc:sqlite:${home.ledgerFile}", config.toProperties())
            } catch (failure: SQLiteException) {
                throw failure
            } catch (failure: SQLException) {
                // The driver gives no reason when it cannot unpack its native library.
                val folder = System.getProperty("java.io.tmpdir")
                throw IOException("Cannot load SQLite. Check that the temp folder $folder is writable.", failure)
            }

        /** SQLite skips the busy timeout when two connections switch a new file to WAL, so this retries. */
        private fun turnOnWal(connection: Connection) {
            val deadline = System.nanoTime() + BUSY_TIMEOUT_MS * 1_000_000L
            while (true) {
                try {
                    connection.query("PRAGMA journal_mode = WAL") { it.getString(1) }
                    return
                } catch (busy: SQLiteException) {
                    if (busy.errorCode != SQLiteErrorCode.SQLITE_BUSY.code || System.nanoTime() > deadline) throw busy
                    Thread.sleep(WAL_RETRY_MS)
                }
            }
        }
    }
}
