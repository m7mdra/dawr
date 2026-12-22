package dawr.cli

import dawr.core.ExitCode
import dawr.core.HolderKey
import dawr.core.Ledger
import dawr.core.ProcessControl
import dawr.core.ProcessRef
import dawr.core.RunningCommand
import dawr.core.STOP_GRACE
import dawr.core.beat
import dawr.core.endCommand
import dawr.core.lossOf
import dawr.core.processControl
import dawr.core.startCommand
import dawr.core.stopCommand
import java.sql.SQLException
import java.time.Clock
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs a command and keeps its lease in use. Every [pause] it checks that the lease is still there. */
internal class CommandWatcher(
    private val clock: Clock,
    private val err: (String) -> Unit,
    private val pause: Duration,
    private val processes: ProcessControl = processControl(),
) {
    /** Returns the exit code for `dawr exec`. */
    fun run(ledger: Ledger, key: HolderKey, command: List<String>, env: Map<String, String>, max: Duration?): Int =
        StopWithUs().use { guard ->
            val running = ledger.startCommand(key, commandLine(command), now()) { processes.start(command, env).also { guard.process = it } }
            val ledgerErrors = LedgerErrors()
            val end = watch(ledger, running, max, ledgerErrors)
            if (end is End.Exited) waitForLeftovers(running)
            // If the ledger fails, the next command that opens it does this.
            ledgerErrors.tolerate {
                if (ledger.stopCommand(running, processes)) {
                    ledger.endCommand(running, end.result, now())
                } else {
                    err("dawr: a part of the command does not stop. Its device stays held until it does.")
                }
                guard.process = null
            }
            end.message?.let { err("dawr: $it") }
            end.code
        }

    private sealed class End(val code: Int, val result: String, val message: String?) {
        class Exited(code: Int) : End(code, "exit $code", null)

        class TooLong(max: Duration, lease: Long) : End(
            ExitCode.MAX_EXCEEDED.code,
            "stopped after ${exactDuration(max.toSeconds())} (--max)",
            "stopped the command after ${exactDuration(max.toSeconds())} (--max). Lease $lease is still yours.",
        )

        class Lost(reason: String, lease: Long) :
            End(ExitCode.LEASE_LOST.code, "stopped: $reason", "stopped the command, because lease $lease was lost: $reason")
    }

    private fun watch(ledger: Ledger, command: RunningCommand, max: Duration?, errors: LedgerErrors): End {
        val start = System.nanoTime()
        var checks = 0
        while (true) {
            val left = max?.minusNanos(System.nanoTime() - start)
            if (left != null && !left.isPositive) return End.TooLong(max, command.leaseId)
            processes.waitFor(command.process, if (left != null && left < pause) left else pause)?.let { return End.Exited(it) }
            errors.tolerate {
                ledger.lossOf(command)?.let { return End.Lost(it, command.leaseId) }
                if (++checks % CHECKS_PER_BEAT == 0) ledger.beat(command, now())
            }
        }
    }

    private fun waitForLeftovers(command: RunningCommand) {
        val deadline = System.nanoTime() + LEFTOVER_GRACE.toNanos()
        while (processes.isAlive(command.process) && System.nanoTime() < deadline) Thread.sleep(20)
    }

    /** A ledger that is busy or broken is no reason to stop a test. */
    private inner class LedgerErrors {
        private var reported = false

        inline fun tolerate(block: () -> Unit) {
            try {
                block()
            } catch (failure: SQLException) {
                if (!reported) err("dawr: cannot use the ledger: ${failure.message}. The command goes on.")
                reported = true
            }
        }
    }

    /** Stops the command when this process ends early, by a signal or a failure. After a signal the ledger can still note it. */
    private inner class StopWithUs : AutoCloseable {
        @Volatile var process: ProcessRef? = null
        private val done = CountDownLatch(1)
        private val hook = Thread {
            process?.let {
                processes.stop(it, STOP_GRACE)
                done.await(3, TimeUnit.SECONDS)
            }
        }

        init {
            Runtime.getRuntime().addShutdownHook(hook)
        }

        override fun close() {
            process?.let { processes.stop(it, STOP_GRACE) }
            done.countDown()
            try {
                Runtime.getRuntime().removeShutdownHook(hook)
            } catch (_: IllegalStateException) {
                // The hook is running.
            }
        }
    }

    private fun now() = clock.instant().epochSecond

    private companion object {
        const val CHECKS_PER_BEAT = 10
        val LEFTOVER_GRACE: Duration = Duration.ofSeconds(2)
    }
}

private val plain = Regex("[A-Za-z0-9_./:=@%+,{}-]+")

/** As a shell would read it. */
private fun commandLine(command: List<String>) =
    command.joinToString(" ") { if (plain.matches(it)) it else "'" + it.replace("'", "'\\''") + "'" }
