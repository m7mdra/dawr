package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.convert
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import dawr.core.ExitCode
import dawr.core.Lease
import dawr.core.HolderKey
import dawr.core.Ledger
import dawr.core.NotHolderException
import dawr.core.UnknownLeaseException
import dawr.core.UnknownTicketException
import dawr.core.release
import dawr.core.releaseNow
import dawr.core.renew
import java.time.Clock

/** Turns a refused or unknown lease or ticket into its exit code. [key] is the lease, if there is one. */
internal fun <T> asHolder(key: HolderKey? = null, block: () -> T): T =
    try {
        block()
    } catch (refused: NotHolderException) {
        throw CliktError(refused.message, statusCode = ExitCode.NOT_HOLDER.code)
    } catch (unknown: UnknownLeaseException) {
        val wayBack = key?.let { unknown.takenOver?.toText(it) }
        throw CliktError(listOfNotNull(unknown.message, wayBack).joinToString("\n"), statusCode = ExitCode.UNKNOWN_LEASE.code)
    } catch (unknown: UnknownTicketException) {
        throw CliktError(unknown.message, statusCode = ExitCode.UNKNOWN_LEASE.code)
    }

internal fun CliktCommand.leaseArgument() = argument("LEASE", help = "Lease id with its suffix, as `dawr claim` printed it")
    .convert { HolderKey.parse(it) ?: fail("a lease id looks like 7-k3f9x2mq") }

/** A command that only the holder of a lease may run. */
internal abstract class LeaseCommand(name: String, private val openLedger: () -> Ledger, private val clock: Clock, private val out: (String) -> Unit) :
    CliktCommand(name) {
    protected val key by leaseArgument()
    private val json by option("--json", help = "Print JSON").flag()

    protected abstract fun change(ledger: Ledger, key: HolderKey, now: Long): Lease
    protected abstract fun text(lease: Lease): String
    protected abstract fun json(lease: Lease): String

    override fun run() {
        val lease = asHolder(key) { openLedger().use { change(it, key, clock.instant().epochSecond) } }
        out(if (json) json(lease) else text(lease))
    }
}

internal class RenewCommand(openLedger: () -> Ledger, clock: Clock, out: (String) -> Unit) : LeaseCommand("renew", openLedger, clock, out) {
    override fun help(context: Context) = "Resets the idle timer of a lease."
    override fun change(ledger: Ledger, key: HolderKey, now: Long) = ledger.renew(key, now)
    override fun text(lease: Lease) = "Renewed lease ${lease.id}." + lease.idleSecs?.let { " It expires after ${exactDuration(it)} without activity." }.orEmpty()
    override fun json(lease: Lease) = lease.toJson()
}

internal class ReleaseCommand(openLedger: () -> Ledger, clock: Clock, out: (String) -> Unit) : LeaseCommand("release", openLedger, clock, out) {
    private val immediately by option("--now", help = "Stop a running command").flag()

    override fun help(context: Context) = "Ends a lease and frees its device. A running command may finish first."
    override fun change(ledger: Ledger, key: HolderKey, now: Long) = if (immediately) ledger.releaseNow(key, now) else ledger.release(key, now)
    override fun text(lease: Lease) = "Released lease ${lease.id}. ${lease.deviceId} is free" + when {
        !lease.ending -> "."
        !lease.running -> " when it is clear."
        immediately -> " when the running command has stopped."
        else -> " when the running command has finished."
    }
    override fun json(lease: Lease) = lease.toReleasedJson()
}
