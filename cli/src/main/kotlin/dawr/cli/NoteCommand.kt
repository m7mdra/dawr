package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.validate
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import dawr.core.Ledger
import dawr.core.note
import java.time.Clock

internal class NoteCommand(private val openLedger: () -> Ledger, private val clock: Clock, private val out: (String) -> Unit) : CliktCommand("note") {
    private val key by leaseArgument()
    private val text by argument("TEXT", help = "What to remember, such as how far a long script is")
        .validate { text -> textProblem(text)?.let { fail(it) } }
    private val json by option("--json", help = "Print JSON").flag()

    override fun help(context: Context) = "Writes a line to the event log. It does not count as use of the lease."

    override fun run() = asHolder(key) {
        val line = oneLine(text)
        openLedger().use { it.note(key, line, clock.instant().epochSecond) }
        out(if (json) notedJson(key.id, line) else "Noted.")
    }
}
