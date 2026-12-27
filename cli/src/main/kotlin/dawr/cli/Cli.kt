package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.PrintHelpMessage
import com.github.ajalt.clikt.core.PrintMessage
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.context
import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.eagerOption
import dawr.core.DawrHome
import dawr.core.DeviceProvider
import dawr.core.ExitCode
import dawr.core.Ledger
import dawr.core.dawrVersion
import dawr.core.reap
import java.time.Clock

/** Parses the arguments, runs one command and returns its exit code. */
class Cli(
    private val env: Map<String, String>,
    private val clock: Clock,
    private val out: (String) -> Unit,
    private val err: (String) -> Unit,
    private val providers: List<DeviceProvider>,
    private val timing: Timing = Timing(),
) {
    fun run(args: List<String>): Int {
        val home = DawrHome.resolve(env)
        val waiter = Waiter(::openLedger, providers, clock, err, timing)
        val root = DawrCommand().subcommands(
            ListCommand(::openLedger, providers, clock, out, err),
            StatusCommand(::openLedger, clock, out),
            ClaimCommand(::openLedger, providers, waiter, env, clock, out, err),
            WaitCommand(::openLedger, waiter, out),
            CancelCommand(::openLedger, clock, out),
            BootCommand(::openLedger, providers, home, clock, timing.pause, out, err),
            ExecCommand(::openLedger, providers, CommandWatcher(clock, err, timing.pause), env, clock, err),
            NoteCommand(::openLedger, clock, out),
            RenewCommand(::openLedger, clock, out),
            ReleaseCommand(::openLedger, clock, out),
            RequestsCommand(::openLedger, clock, timing.pause, out),
            DeclineCommand(::openLedger, clock, out),
            AddCommand(::openLedger, clock, out),
            UiCommand(env, home, providers, clock, out),
            GuardCommand(env, out, err),
            HookConfigCommand(out),
        )
        return try {
            root.parse(args)
            ExitCode.SUCCESS.code
        } catch (stop: CliktError) {
            val code = exitCode(stop)
            root.getFormattedHelp(stop)?.takeIf { it.isNotBlank() }?.let(if (code == ExitCode.SUCCESS.code) out else err)
            code
        } catch (failure: Throwable) {
            err("dawr: ${describe(failure)}")
            UNEXPECTED_FAILURE
        }
    }

    /** Unused leases and tickets end first, so no command shows or uses one. */
    private fun openLedger() = Ledger.open(DawrHome.resolve(env), providers).also { it.reap(clock.instant().epochSecond) }

    private fun exitCode(stop: CliktError) = when {
        stop is UsageError || stop is PrintHelpMessage && stop.error -> ExitCode.USAGE.code
        else -> stop.statusCode
    }

    private fun describe(failure: Throwable) =
        (failure.message ?: failure.javaClass.simpleName).replace(Regex("\\s+"), " ")

    private companion object {
        const val UNEXPECTED_FAILURE = 1
    }
}

private class DawrCommand : CliktCommand(name = "dawr") {
    init {
        // Otherwise `@anna` in a note is read as the name of a file with more arguments.
        context { readArgumentFile = null }
        eagerOption("--version", help = "Show the version and exit") { throw PrintMessage("dawr $dawrVersion") }
    }

    override fun help(context: Context) = "Lets coding agents take turns on test devices."
    override fun run() = Unit
}
