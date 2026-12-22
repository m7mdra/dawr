package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.validate
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.options.validate
import com.github.ajalt.clikt.parameters.types.choice
import dawr.core.DeviceKind
import dawr.core.Ledger
import dawr.core.NativeIdTakenException
import dawr.core.addDevice
import java.time.Clock

internal class AddCommand(
    private val openLedger: () -> Ledger,
    private val clock: Clock,
    private val out: (String) -> Unit,
) : CliktCommand(name = "add") {
    private val nativeId by argument("ID", help = "Id of the computer, such as its host name").validate { require(it.isNotBlank()) { "must not be blank" } }
    private val kind by option("--kind", help = "Kind of device. Dawr finds the other kinds by itself").choice(DeviceKind.entries.filter { it.addedByHand }.associateBy { it.id }).required()
    private val name by option("--name", help = "Name to show").required().validate { require(it.isNotBlank()) { "must not be blank" } }
    private val json by option("--json", help = "Print JSON").flag()

    override fun help(context: Context) = "Registers a computer, such as this one."

    override fun run() {
        val device = try {
            openLedger().use { it.addDevice(nativeId, kind, name, clock.instant().epochSecond) }
        } catch (taken: NativeIdTakenException) {
            throw UsageError(taken.message)
        }
        out(if (json) device.toJson() else "Added ${device.id}")
    }
}
