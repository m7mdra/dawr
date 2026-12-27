package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.multiple
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.option
import dawr.core.CannotRunException
import dawr.core.Device
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.ExitCode
import dawr.core.HolderKey
import dawr.core.Ledger
import dawr.core.held
import dawr.core.discovery.ToolFailedException
import dawr.core.listDevices
import dawr.core.otherDeviceIn
import dawr.core.refreshDevices
import dawr.core.takeRequest
import dawr.core.takenOver
import java.sql.SQLException
import java.time.Clock
import java.time.Duration

internal class ExecCommand(
    private val openLedger: () -> Ledger,
    private val providers: List<DeviceProvider>,
    private val watcher: CommandWatcher,
    private val env: Map<String, String>,
    private val clock: Clock,
    private val err: (String) -> Unit,
) : CliktCommand(name = "exec") {
    private val key by leaseArgument()
    private val max by option("--max", help = "Stop the command after this time, such as 90s, 30m or 2h, and exit ${ExitCode.MAX_EXCEEDED.code}")
        .convert { parseDuration(it) ?: fail("use a time such as 90s, 30m or 2h") }
    private val command by argument("COMMAND", help = "The command, after --. \"{device}\" becomes the adb serial or the UDID").multiple(required = true)

    override fun help(context: Context) = "Runs a command on the device of a lease. The lease does not expire while it runs."

    override fun run() {
        if (FOLDER_GONE in env) throw CliktError("The folder that this command runs in was deleted, or you may not read it. Change to another folder first.", statusCode = 126)
        val code = asHolder(key) {
            openLedger().use { ledger ->
                val device = online(ledger, ledger.held(key, now()).device)
                val expanded = command.map { it.replace("{device}", device.nativeId) }
                otherDeviceIn(expanded, device, ledger.listDevices().map { it.device })?.let { throw CliktError(it, statusCode = ExitCode.USAGE.code) }
                try {
                    watcher.run(ledger, key, expanded, env + variables(device), max?.let(Duration::ofSeconds))
                        .also { tellHolder(ledger, device, lost = it == ExitCode.LEASE_LOST.code) }
                } catch (failure: CannotRunException) {
                    throw CliktError(failure.message, statusCode = failure.exitCode)
                }
            }
        }
        if (code != ExitCode.SUCCESS.code) throw ProgramResult(code)
    }

    /** An agent that waited for the command could not hear anything until now. */
    private fun tellHolder(ledger: Ledger, device: Device, lost: Boolean) {
        val news = try {
            if (lost) ledger.takenOver(key)?.toText(key) else ledger.takeRequest(key.id, now())?.toText(device.id, "$key")
        } catch (_: SQLException) {
            // The command has run, so its exit code counts. The request stays open for the next look.
            null
        }
        news?.let { err("dawr: $it") }
    }

    /** The port of an emulator can go to another one, and any device can go offline, so it has to confirm both. */
    private fun online(ledger: Ledger, known: Device): Device {
        if (known.state == DeviceState.ONLINE && providers.filter { known.kind in it.kinds }.all { confirms(it, known) }) return known
        val look = ledger.refreshDevices(providers, clock)
        look.warnings.forEach { err("dawr: $it") }
        val device = ledger.held(key, now()).device
        val problem = when {
            device.state != DeviceState.ONLINE -> "is ${device.state.id}"
            device.id !in look.answered -> "does not answer"
            else -> return device
        }
        val hint = if (device.state == DeviceState.SHUTDOWN) " Start it with `dawr boot LEASE`." else ""
        throw CliktError("${device.id} $problem, so the command did not run.$hint", statusCode = ExitCode.NO_MATCH.code)
    }

    private fun confirms(provider: DeviceProvider, device: Device) =
        try {
            provider.isAtItsAddress(device)
        } catch (_: ToolFailedException) {
            false
        }

    private fun variables(device: Device): Map<String, String> {
        val address = when (device.kind.platform) {
            "android" -> mapOf("ANDROID_SERIAL" to device.nativeId)
            "ios" -> mapOf("DAWR_UDID" to device.nativeId)
            else -> emptyMap()
        }
        return address + mapOf("DAWR_LEASE" to "${key.id}", "DAWR_DEVICE" to device.id)
    }

    private fun now() = clock.instant().epochSecond

    private companion object {
        /** The start script sets it. */
        const val FOLDER_GONE = "DAWR_FOLDER_GONE"
    }
}
