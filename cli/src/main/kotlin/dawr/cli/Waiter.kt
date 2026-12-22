package dawr.cli

import dawr.core.DeviceProvider
import dawr.core.HolderKey
import dawr.core.Ledger
import dawr.core.LookBlockedException
import dawr.core.Turn
import dawr.core.checkIn
import dawr.core.grantQueue
import dawr.core.refreshDevices
import dawr.core.stopWaiting
import java.time.Clock
import java.time.Duration

/** Waits until a ticket has a device. It looks for devices itself, because a device is handed out only after a look. */
internal class Waiter(
    private val providers: List<DeviceProvider>,
    private val clock: Clock,
    private val err: (String) -> Unit,
    private val pause: Duration,
) {
    private val reported = mutableSetOf<String>()

    /** Returns [Turn.Waiting] only when the [timeout] has passed. */
    fun wait(ledger: Ledger, ticket: HolderKey, timeout: Duration? = null): Turn {
        val start = System.nanoTime()
        fun elapsed() = Duration.ofNanos(System.nanoTime() - start)
        val pid = ProcessHandle.current().pid()
        var leases: Set<Long>? = null
        var lookedAt = Duration.ZERO
        while (true) {
            val turn = when (val turn = ledger.checkIn(ticket, pid, now())) {
                is Turn.Granted -> return turn
                is Turn.Waiting -> turn
            }
            val left = timeout?.minus(elapsed()) ?: PATIENCE
            if (!left.isPositive) return ledger.stopWaiting(ticket, now())
            val mayBeFree = leases?.any { it !in turn.leases } ?: true
            leases = turn.leases
            if (mayBeFree || elapsed() - lookedAt >= if (turn.first) FIRST_LOOKS_EVERY else OTHERS_LOOK_EVERY) {
                look(ledger, minOf(left, PATIENCE))
                lookedAt = elapsed()
            } else {
                Thread.sleep(minOf(left, pause))
            }
        }
    }

    private fun look(ledger: Ledger, patience: Duration) {
        val problems = try {
            val refresh = ledger.refreshDevices(providers, clock, patience)
            ledger.grantQueue(refresh.answered, now())
            refresh.warnings
        } catch (blocked: LookBlockedException) {
            listOfNotNull(blocked.message)
        }
        problems.filter(reported::add).forEach { err("dawr: $it") }
    }

    private fun now() = clock.instant().epochSecond

    private companion object {
        val PATIENCE: Duration = Duration.ofSeconds(60)
        val FIRST_LOOKS_EVERY: Duration = Duration.ofSeconds(10)
        val OTHERS_LOOK_EVERY: Duration = Duration.ofSeconds(60)
    }
}
