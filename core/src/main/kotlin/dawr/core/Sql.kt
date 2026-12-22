package dawr.core

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet

internal fun Connection.execute(sql: String, vararg args: Any?) {
    prepareStatement(sql).use { it.bind(args); it.execute() }
}

internal fun <T> Connection.query(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { statement ->
        statement.bind(args)
        statement.executeQuery().use { rows -> buildList { while (rows.next()) add(map(rows)) } }
    }

private fun PreparedStatement.bind(args: Array<out Any?>) =
    args.forEachIndexed { index, value -> setObject(index + 1, value) }
