package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.validate
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import dawr.core.ExitCode
import dawr.core.HolderKey
import dawr.core.Ledger
import dawr.core.MAX_REQUEST_TEXT
import dawr.core.NoRequestException
import dawr.core.Request
import dawr.core.UnknownLeaseException
import dawr.core.decline
import dawr.core.held
import dawr.core.request
import dawr.core.takeRequest
import java.time.Clock
import java.time.Duration

/** An agent or a person reads the text, so it is short and has one line. Null when it is neither blank nor too long. */
internal fun textProblem(text: String): String? = when {
    text.isBlank() -> "must not be blank"
    text.length > MAX_REQUEST_TEXT -> "must not be longer than $MAX_REQUEST_TEXT characters"
    else -> null
}

internal fun oneLine(text: String) = text.replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim()

/** Shows the holder of a lease who asks for its device. It does not count as use of the lease. */
internal class RequestsCommand(
    private val openLedger: () -> Ledger,
    private val clock: Clock,
    private val pause: Duration,
    private val out: (String) -> Unit,
) : CliktCommand("requests") {
    private val key by leaseArgument()
    private val wait by option("--wait", help = "Wait until somebody asks or you release the lease. Run it as a background command").flag()
    private val json by option("--json", help = "Print JSON").flag()

    override fun help(context: Context) = "Shows who asks for the device of a lease, and why."

    override fun run() = asHolder(key) {
        openLedger().use { ledger ->
            val device = ledger.held(key, now()).device
            var nobody = "Nobody asks for lease ${key.id}."
            val request = try {
                next(ledger)
            } catch (ended: UnknownLeaseException) {
                if (!wait || !ended.released) throw ended
                nobody = "Lease ${key.id} was released."
                null
            }
            request?.let { ledger.takeRequest(it.leaseId, now()) }
            out(if (json) request.toJson() else request?.toText(device.id, "$key") ?: nobody)
        }
    }

    private fun next(ledger: Ledger): Request? {
        while (true) {
            ledger.request(key, now())?.let { return it }
            if (!wait) return null
            Thread.sleep(pause)
        }
    }

    private fun now() = clock.instant().epochSecond
}

internal class DeclineCommand(private val openLedger: () -> Ledger, private val clock: Clock, private val out: (String) -> Unit) : CliktCommand("decline") {
    private val key by leaseArgument()
    private val message by argument("MESSAGE", help = "Why the device stays with you, or when it is free")
        .validate { text -> textProblem(text)?.let { fail(it) } }
    private val json by option("--json", help = "Print JSON").flag()

    override fun help(context: Context) = "Says no to the one who asks for the device of a lease."

    override fun run() = asHolder(key) {
        val declined = try {
            openLedger().use { it.decline(key, oneLine(message), clock.instant().epochSecond) }
        } catch (nobody: NoRequestException) {
            throw CliktError(nobody.message, statusCode = ExitCode.NO_MATCH.code)
        }
        out(if (json) declined.toJson() else "Declined the request of ${declined.owner}. Lease ${key.id} is still yours.")
    }
}
