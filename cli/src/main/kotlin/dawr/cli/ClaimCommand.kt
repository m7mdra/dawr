package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.validate
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.int
import dawr.core.AmbiguousAskException
import dawr.core.Ask
import dawr.core.ClaimRequest
import dawr.core.ClaimResult
import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.ExitCode
import dawr.core.GRACE_SECS
import dawr.core.HolderKey
import dawr.core.Ledger
import dawr.core.ListedDevice
import dawr.core.NotTakenOverException
import dawr.core.Turn
import dawr.core.Want
import dawr.core.WantedKind
import dawr.core.claim
import dawr.core.duration
import dawr.core.freeInstead
import dawr.core.refreshDevices
import java.time.Clock

internal fun CliktCommand.bindPidOption() = option("--bind-pid", metavar = "PID", help = "End the lease when this process is gone")
    .convert { text ->
        val pid = text.toLongOrNull() ?: fail("a pid is a number")
        if (ProcessHandle.of(pid).map { it.isAlive }.orElse(false)) pid else fail("there is no process $pid")
    }

internal class ClaimCommand(
    private val openLedger: () -> Ledger,
    private val providers: List<DeviceProvider>,
    private val waiter: Waiter,
    private val env: Map<String, String>,
    private val clock: Clock,
    private val out: (String) -> Unit,
    private val err: (String) -> Unit,
) : CliktCommand(name = "claim") {
    private val platform by option("--platform", help = "Platform").choice(*DeviceKind.entries.map { it.platform }.distinct().toTypedArray())
    private val kind by option("--kind", help = "Kind of device").choice(WantedKind.entries.associateBy { it.id })
    private val device by option("--device", help = "Part of an id or name").validate { require(it.isNotBlank()) { "must not be blank" } }
    private val minOs by option("--min-os", help = "API level on Android, major version on iOS").int()
    private val owner by option("--owner", help = "Label to show. Default: DAWR_OWNER, then the user name")
    private val purpose by option("--purpose", help = "What the device is for")
    private val idle by option("--idle", help = "End the lease after this time without activity, such as 90s, 30m or 2h")
        .convert { parseDuration(it) ?: fail("use a time such as 90s, 30m or 2h") }
    private val boundPid by bindPidOption()
    private val wait by option("--wait", help = "When every match is held, join the queue and wait for a device").flag()
    private val queue by option("--queue", help = "When every match is held, join the queue and print a ticket for `dawr wait`").flag()
    private val ask by option("--ask", metavar = "REASON", help = "With --wait or --queue: ask the holder for the device. The holder may say no")
        .validate { text -> textProblem(text)?.let { fail(it) } }
    private val back by option("--back", metavar = "LEASE", help = "With --ask: the lease that a person took over. The request goes before those of other agents while the person has the device")
        .convert { HolderKey.parse(it) ?: fail("a lease id looks like 7-k3f9x2mq") }
    private val json by option("--json", help = "Print JSON").flag()

    override fun help(context: Context) = "Takes a free device. Give it back with `dawr release`."

    override fun run() {
        val request = ClaimRequest(Want(platform, kind, device, minOs), ownerLabel(), purpose, idle ?: defaultIdle(), boundPid)
        if (wait && queue) throw UsageError("Use --wait or --queue, not both.")
        if (queue && boundPid != null) throw UsageError("A ticket has no lease yet. Give --bind-pid to `dawr wait`.")
        if (ask != null && !wait && !queue) throw UsageError("Use --ask with --wait or --queue.")
        if (back != null && ask == null) throw UsageError("Use --back with --ask.")
        val result = openLedger().use { ledger ->
            val refresh = ledger.refreshDevices(providers, clock)
            refresh.warnings.forEach { err("dawr: $it") }
            val result = claim(ledger, request, refresh.answered)
            if (wait && result is ClaimResult.Queued) waitFor(ledger, result) else result
        }
        when (result) {
            is ClaimResult.Granted -> out(if (json) result.toJson() else result.toText())
            is ClaimResult.Queued -> out(if (json) result.toJson() else queued(result))
            is ClaimResult.Busy -> throw CliktError(busy(result.held), statusCode = ExitCode.BUSY.code)
            is ClaimResult.NoMatch -> throw CliktError(noMatch(result.unusable), statusCode = ExitCode.NO_MATCH.code)
        }
    }

    private fun claim(ledger: Ledger, request: ClaimRequest, answered: Set<String>): ClaimResult = asHolder {
        try {
            val result = ledger.claim(request, answered, now(), queue = wait || queue, ask = ask?.let { Ask(oneLine(it), back) })
            if (result is ClaimResult.Queued) {
                if (result.late) err("dawr: the person has given that device back since, so this request has no priority")
                result.notAsked?.let { err("dawr: the holder was not asked: ${it.reason}") }
            }
            result
        } catch (ambiguous: AmbiguousAskException) {
            throw UsageError(ambiguous.message)
        } catch (other: NotTakenOverException) {
            throw UsageError(other.message)
        }
    }

    private fun waitFor(ledger: Ledger, queued: ClaimResult.Queued): ClaimResult.Granted {
        queued.notAsked?.declined?.let { throw CliktError(afterNo(it, queued.ticket, ledger.freeInstead(queued.ticket)), statusCode = ExitCode.WAIT_TIMED_OUT.code) }
        err("dawr: waiting with ticket ${queued.ticket} at position ${queued.position}")
        return (asHolder { waiter.wait(ledger, queued.ticket, boundPid = boundPid) } as Turn.Granted).lease
    }

    private fun now() = clock.instant().epochSecond

    private fun ownerLabel() = listOf(owner, env["DAWR_OWNER"], System.getProperty("user.name")).firstOrNull { !it.isNullOrBlank() } ?: "unknown"

    private fun defaultIdle(): Long {
        val text = env["DAWR_IDLE_SECS"] ?: return DEFAULT_IDLE_SECS
        return parseDuration("${text}s") ?: throw UsageError("DAWR_IDLE_SECS must be a number of seconds, not \"$text\".")
    }

    private fun queued(result: ClaimResult.Queued) = """
        ticket: ${result.ticket}
        position: ${result.position}
        wait: dawr wait --ticket ${result.ticket}
        cancel: dawr cancel ${result.ticket}
        expires: after ${exactDuration(GRACE_SECS)} without a running `dawr wait`
    """.trimIndent()

    private fun busy(held: List<ListedDevice>) = listOf(
        lines("busy: no free device matches.", held.map { it.device.id to heldBy(it) + if (it.waiting > 0) ", ${it.waiting} waiting" else "" }),
        "queue: run `dawr claim --wait`, or `dawr claim --queue` and then",
        "       `dawr wait --ticket N` as a background command",
        "ask: run `dawr claim --device ID --wait --ask \"REASON\"` to ask the holder for its device",
    ).joinToString("\n")

    private fun heldBy(held: ListedDevice): String {
        val lease = checkNotNull(held.lease)
        if (!lease.confirmed) return "granted to ${lease.owner} ${duration(now() - lease.grantedAt)} ago, not collected yet"
        if (lease.ofPerson) return "held by ${who(lease.owner, lease.ownerKind)} for ${duration(now() - lease.grantedAt)}, ${lease.endForPeople(now())}"
        if (lease.ending) return "ending, and free when " + if (lease.running) "the running command of ${lease.owner} has finished" else "the device is clear"
        if (lease.running) return "held by ${lease.owner} for ${duration(now() - lease.grantedAt)}, running a command"
        val expiry = lease.idleSecs?.let { ", idle expiry in ${duration(lease.lastActivity + it - now())}" }.orEmpty()
        return "held by ${lease.owner} for ${duration(now() - lease.grantedAt)}$expiry"
    }

    private fun noMatch(unusable: List<Device>): String = when {
        unusable.isNotEmpty() -> lines(
            "no match: these devices match, but cannot be used now.",
            unusable.map { it.id to if (it.state in setOf(DeviceState.ONLINE, DeviceState.SHUTDOWN)) "did not answer" else it.state.id },
        )
        platform != null && !hasSource(platform!!) -> "no match: this machine has no tool that finds $platform devices."
        else -> "no match: no device fits the filters. Run `dawr list` to see the devices."
    }

    private fun lines(title: String, rows: List<Pair<String, String>>) =
        (listOf(title) + rows.map { (id, text) -> "  $id  $text".replace(Regex("\\p{Cntrl}+"), " ") }).joinToString("\n")

    private fun hasSource(platform: String) = DeviceKind.entries.any { it.platform == platform && it.addedByHand } ||
        providers.any { source -> source.kinds.any { it.platform == platform } && runCatching { source.isAvailable() }.getOrDefault(true) }

    private companion object {
        const val DEFAULT_IDLE_SECS = 1_800L
    }
}
