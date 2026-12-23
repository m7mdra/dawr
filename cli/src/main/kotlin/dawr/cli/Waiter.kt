package dawr.cli

import com.github.ajalt.clikt.core.CliktError
import dawr.core.DeviceProvider
import dawr.core.ExitCode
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
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Waits until a ticket has a device. It looks for devices itself, because a device is handed out only after a look. */
internal class Waiter(
    private val openLedger: () -> Ledger,
    private val providers: List<DeviceProvider>,
    private val clock: Clock,
    private val err: (String) -> Unit,
    private val timing: Timing,
) {
    /**
     * Returns [Turn.Waiting] only when the [timeout] has passed. It finishes a look that it runs, even if that takes longer.
     * The lease ends when the process [boundPid] is gone. A no of the holder ends the wait, so the agent can decide what to
     * do. One that is older than this wait does not, unless the same command has [asked].
     */
    fun wait(ledger: Ledger, ticket: HolderKey, timeout: Duration? = null, boundPid: Long? = null, asked: Boolean = false): Turn =
        Looks().use { wait(ledger, ticket, timeout, boundPid, asked, it) }

    private fun wait(ledger: Ledger, ticket: HolderKey, timeout: Duration?, boundPid: Long?, asked: Boolean, looks: Looks): Turn {
        val start = System.nanoTime()
        val pid = ProcessHandle.current().pid()
        var leases: Set<Long>? = null
        var answer: String? = null
        var knownNo = false
        while (true) {
            val turn = when (val turn = ledger.checkIn(ticket, pid, now(), boundPid)) {
                is Turn.Granted -> return turn
                is Turn.Waiting -> turn
            }
            val no = turn.request?.declined
            if (leases == null) knownNo = no != null && !asked
            if (no != null && !knownNo) {
                // The device can still have come at the last moment.
                return ledger.stopWaiting(ticket, now(), boundPid) as? Turn.Granted
                    ?: throw CliktError(afterNo(no, ticket), statusCode = ExitCode.WAIT_TIMED_OUT.code)
            }
            turn.request?.answer()?.takeIf { it != answer }?.let {
                answer = it
                err("dawr: $it")
            }
            val left = timeout?.minusNanos(System.nanoTime() - start) ?: timing.pause
            val timeIsUp = !left.isPositive
            if (timeIsUp && !looks.looking) return ledger.stopWaiting(ticket, now(), boundPid)
            // When a lease ends, a device may be free.
            if (leases == null || leases.any { it !in turn.leases }) looks.wanted = true
            leases = turn.leases
            looks.startIfDue(if (turn.first) timing.firstLooksEvery else timing.othersLookEvery)
            looks.await(if (timeIsUp) timing.pause else minOf(left, timing.pause))
        }
    }

    /** Looks for devices in the background. A look can take a minute, and the ticket needs a sign of life before that. */
    private inner class Looks : AutoCloseable {
        private val thread = Executors.newSingleThreadExecutor { Thread(it, "look for devices").apply { isDaemon = true } }
        private val reported = mutableSetOf<String>()
        private var running: Future<List<String>>? = null
        private var endedAt = System.nanoTime()
        @Volatile private var hasTurn = false
        var wanted = false

        /**
         * True while this process asks the devices, and not when it waits for another one that does. Such a look must end:
         * if every short wait stopped its own, a free device would go to nobody.
         */
        val looking get() = running != null && hasTurn

        fun startIfDue(every: Duration) {
            if (running != null || !wanted && System.nanoTime() - endedAt < every.toNanos()) return
            wanted = false
            hasTurn = false
            running = thread.submit(Callable(::look))
        }

        /** Returns after [limit], or earlier when a look ends. */
        fun await(limit: Duration) {
            val look = running ?: return Thread.sleep(limit)
            val problems = try {
                look.get(limit.toNanos(), TimeUnit.NANOSECONDS)
            } catch (_: TimeoutException) {
                return
            } catch (failure: ExecutionException) {
                throw failure.cause ?: failure
            }
            running = null
            endedAt = System.nanoTime()
            problems.filter(reported::add).forEach { err("dawr: $it") }
        }

        /** A connection cannot be shared between threads, so each look has its own. */
        private fun look(): List<String> = openLedger().use { ledger ->
            try {
                val refresh = ledger.refreshDevices(providers, clock, timing.lookPatience) { hasTurn = true }
                ledger.grantQueue(refresh.answered, now())
                refresh.warnings
            } catch (blocked: LookBlockedException) {
                listOfNotNull(blocked.message)
            }
        }

        /** Stops a look that still runs, with its tools. */
        override fun close() {
            thread.shutdownNow()
            thread.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    private fun now() = clock.instant().epochSecond
}
