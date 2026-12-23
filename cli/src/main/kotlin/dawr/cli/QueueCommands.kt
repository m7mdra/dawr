package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.convert
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import dawr.core.ExitCode
import dawr.core.GRACE_SECS
import dawr.core.HolderKey
import dawr.core.Ledger
import dawr.core.Turn
import dawr.core.cancel
import java.time.Clock
import java.time.Duration

private const val TICKET_FORM = "a ticket looks like 4-k3f9x2mq"

internal class WaitCommand(
    private val openLedger: () -> Ledger,
    private val waiter: Waiter,
    private val out: (String) -> Unit,
) : CliktCommand("wait") {
    private val ticket by option("--ticket", help = "Ticket with its suffix, as `dawr claim --queue` printed it")
        .convert { HolderKey.parse(it) ?: fail(TICKET_FORM) }.required()
    private val timeout by option("--timeout", help = "Stop after this time, such as 50s. The ticket keeps its place for ${GRACE_SECS / 60}m")
        .convert { text -> parseDuration(text)?.let(Duration::ofSeconds) ?: fail("use a time such as 90s, 30m or 2h") }
    private val boundPid by bindPidOption()
    private val json by option("--json", help = "Print JSON").flag()

    override fun help(context: Context) = "Waits until a ticket has a device, then prints the lease."

    override fun run() = asHolder {
        when (val turn = openLedger().use { waiter.wait(it, ticket, timeout, boundPid) }) {
            is Turn.Granted -> out(if (json) turn.lease.toJson() else turn.lease.toText())
            is Turn.Waiting -> {
                val answer = turn.request?.answer()?.let { "$it. " }.orEmpty()
                val message = "wait timed out: ticket ${ticket.id} is at position ${turn.position}. $answer" +
                    "Run the same command within ${exactDuration(GRACE_SECS)} to keep the place."
                throw CliktError(message, statusCode = ExitCode.WAIT_TIMED_OUT.code)
            }
        }
    }
}

internal class CancelCommand(private val openLedger: () -> Ledger, private val clock: Clock, private val out: (String) -> Unit) : CliktCommand("cancel") {
    private val ticket by argument("TICKET", help = "Ticket with its suffix").convert { HolderKey.parse(it) ?: fail(TICKET_FORM) }
    private val json by option("--json", help = "Print JSON").flag()

    override fun help(context: Context) = "Leaves the queue."

    override fun run() = asHolder {
        val cancelled = openLedger().use { it.cancel(ticket, clock.instant().epochSecond) }
        out(if (json) cancelled.toCancelledJson() else "Cancelled ticket ${cancelled.id}.")
    }
}
