package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import dawr.core.DawrHome
import dawr.core.Device
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.ExitCode
import dawr.core.Ledger
import dawr.core.RunningCommand
import dawr.core.discovery.ToolFailedException
import dawr.core.endCommand
import dawr.core.held
import dawr.core.listDevices
import dawr.core.lossOf
import dawr.core.refreshDevices
import dawr.core.startBoot
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import kotlin.io.path.readLines

internal class BootCommand(
    private val openLedger: () -> Ledger,
    private val providers: List<DeviceProvider>,
    private val home: DawrHome,
    private val clock: Clock,
    private val pause: Duration,
    private val out: (String) -> Unit,
    private val err: (String) -> Unit,
) : CliktCommand(name = "boot") {
    private val key by leaseArgument()
    private val timeout by option("--timeout", help = "Stop waiting after this time, such as 90s or 10m. Default: 5m")
        .convert { text -> parseDuration(text)?.let(Duration::ofSeconds) ?: fail("use a time such as 90s, 30m or 2h") }.default(Duration.ofMinutes(5))
    private val json by option("--json", help = "Print JSON").flag()

    override fun help(context: Context) = "Starts the emulator or simulator of a lease and waits until it can be used."

    override fun run() {
        val device = asHolder {
            openLedger().use { ledger ->
                val device = ledger.held(key, now()).device
                if (!device.kind.canBoot) throw UsageError("${device.id} is not an emulator or a simulator, so Dawr cannot start it.")
                val booting = ledger.startBoot(key, now())
                var result = "failed"
                try {
                    boot(ledger, booting, device).also { result = "ready" }
                } finally {
                    ledger.endCommand(booting, result, now())
                }
            }
        }
        out(if (json) device.toJson() else "ready: ${device.id} (${listOfNotNull(device.nativeId, device.os).joinToString(", ")})\nuse: ${useLine(key, device)}")
    }

    private fun boot(ledger: Ledger, booting: RunningCommand, known: Device): Device {
        val start = System.nanoTime()
        val provider = providers.first { known.kind in it.kinds }
        val log = home.root.resolve("boot-${known.name.replace(Regex("[^A-Za-z0-9._-]"), "_")}.log")
        val current = look(ledger, known)
        val pid = if (current.state == DeviceState.SHUTDOWN) start(provider, current, log) else null
        while (true) {
            if (isReady(provider, current)) look(ledger, known).let { if (it.state == DeviceState.ONLINE) return it }
            ledger.lossOf(booting)?.let { throw CliktError("lease ${key.id} was lost: $it", statusCode = ExitCode.LEASE_LOST.code) }
            if (pid != null && !ProcessHandle.of(pid).map { it.isAlive }.orElse(false)) throw CliktError(stopped(current, log), statusCode = 1)
            if (System.nanoTime() - start > timeout.toNanos()) {
                val limit = exactDuration(timeout.toSeconds())
                throw CliktError("${known.id} was not ready after $limit. It may still be starting.", statusCode = ExitCode.WAIT_TIMED_OUT.code)
            }
            Thread.sleep(pause)
        }
    }

    private fun look(ledger: Ledger, known: Device): Device {
        ledger.refreshDevices(providers, clock).warnings.filter(reported::add).forEach { err("dawr: $it") }
        return ledger.listDevices().first { it.device.id == known.id }.device
    }

    private val reported = mutableSetOf<String>()

    private fun start(provider: DeviceProvider, device: Device, log: Path): Long? {
        err("dawr: starting ${device.id}")
        return try {
            provider.boot(device, log)
        } catch (failure: ToolFailedException) {
            throw CliktError("cannot start ${device.id}: ${failure.message}", statusCode = 1)
        }
    }

    /** A tool that does not answer yet is part of starting up. */
    private fun isReady(provider: DeviceProvider, device: Device) =
        try {
            provider.isReady(device)
        } catch (_: ToolFailedException) {
            false
        }

    private fun stopped(device: Device, log: Path): String {
        val lines = runCatching { log.readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList())
        val reason = lines.lastOrNull { Regex("ERROR|FATAL|PANIC").containsMatchIn(it) } ?: lines.lastOrNull()
        return "${device.id} stopped while it was starting" + reason?.let { ": ${it.trim()}" }.orEmpty() + ". See $log"
    }

    private fun now() = clock.instant().epochSecond
}
