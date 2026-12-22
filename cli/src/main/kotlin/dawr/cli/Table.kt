package dawr.cli

private val controlCharacters = Regex("\\p{Cntrl}+")

/** Lines of a table with aligned columns. A null cell shows as `-`. */
internal fun table(header: List<String>, rows: List<List<Any?>>): List<String> {
    val cells = listOf(header) + rows.map { row -> row.map { it?.toString()?.replace(controlCharacters, " ") ?: "-" } }
    val widths = header.indices.map { column -> cells.maxOf { it[column].length } }
    return cells.map { row -> row.mapIndexed { column, cell -> cell.padEnd(widths[column]) }.joinToString("  ").trimEnd() }
}
