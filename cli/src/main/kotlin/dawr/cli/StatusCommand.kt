package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import dawr.core.Ledger
import dawr.core.status
import java.time.Clock

internal class StatusCommand(
    private val openLedger: () -> Ledger,
    private val clock: Clock,
    private val out: (String) -> Unit,
) : CliktCommand(name = "status") {
    private val json by option("--json", help = "Print JSON").flag()

    override fun help(context: Context) = "Shows devices, leases, the queue and the last events."

    override fun run() {
        val status = openLedger().use { it.status() }
        out(if (json) status.toJson() else StatusText(clock).render(status))
    }
}
