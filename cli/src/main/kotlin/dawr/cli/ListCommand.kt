package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import dawr.core.DeviceProvider
import dawr.core.Lease
import dawr.core.Ledger
import dawr.core.ListedDevice
import dawr.core.grantQueue
import dawr.core.listDevices
import dawr.core.refreshDevices
import java.time.Clock

internal class ListCommand(
    private val openLedger: () -> Ledger,
    private val providers: List<DeviceProvider>,
    private val clock: Clock,
    private val out: (String) -> Unit,
    private val err: (String) -> Unit,
) : CliktCommand(name = "list") {
    private val json by option("--json", help = "Print JSON").flag()

    override fun help(context: Context) = "Finds the devices and lists them with their state and holder."

    override fun run() {
        val devices = openLedger().use { ledger ->
            val refresh = ledger.refreshDevices(providers, clock)
            refresh.warnings.forEach { err("dawr: $it") }
            ledger.grantQueue(refresh.answered, clock.instant().epochSecond)
            ledger.listDevices()
        }
        out(if (json) devices.toJson() else text(devices))
    }

    private fun holder(lease: Lease) = lease.owner + if (!lease.confirmed) " (not collected)" else if (lease.ending) " (ending)" else ""

    private fun text(devices: List<ListedDevice>): String {
        if (devices.isEmpty()) return "No devices found."
        val rows = devices.map { (device, lease) -> listOf(device.id, device.name, device.os, device.state.id, lease?.id, lease?.let(::holder)) }
        return table(listOf("ID", "NAME", "OS", "STATE", "LEASE", "HOLDER"), rows).joinToString("\n")
    }
}
