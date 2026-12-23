package dawr.core

import java.sql.Connection

class LedgerTooNewException(found: Int, supported: Int) :
    Exception("The ledger has schema version $found, but this dawr supports up to $supported. Update dawr.")

internal object Migrations {
    private val files = listOf("1.sql", "2.sql")

    /** Runs inside a write transaction, so parallel first opens apply each step once. */
    fun apply(db: Connection) {
        val current = version(db)
        if (current > files.size) throw LedgerTooNewException(current, files.size)
        if (current == files.size) return
        files.drop(current).forEach { file -> statements(file).forEach { db.execute(it) } }
        db.execute("PRAGMA user_version = ${files.size}")
    }

    fun isCurrent(db: Connection) = version(db) == files.size

    private fun version(db: Connection) = db.query("PRAGMA user_version") { it.getInt(1) }.single()

    private fun statements(file: String): List<String> {
        val path = "/dawr/migrations/$file"
        val script = checkNotNull(javaClass.getResource(path)) { "Missing migration $path" }.readText()
        return split(script)
    }

    /** A statement ends at a `;` that closes its line, apart from a trailing comment. */
    internal fun split(script: String): List<String> {
        val withoutComments = script.lines().joinToString("\n") { it.substringBefore("--").trimEnd() }
        return withoutComments.split(Regex(";\\s*(\\n|$)")).map { it.trim() }.filter { it.isNotEmpty() }
    }
}
