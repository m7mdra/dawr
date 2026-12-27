package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import dawr.core.DawrHome
import dawr.core.DeviceProvider
import dawr.core.ExitCode
import dawr.core.dawrVersion
import dawr.desk.Desk
import dawr.desk.Place
import dawr.desk.Updates
import dawr.desk.commandLink
import dawr.desk.loginItem
import dawr.tui.TerminalUi
import java.time.Clock

/** What coding agents set in the shells that they open. The shell of a person has none of these. */
internal val agentVariables = listOf(
    "CLAUDECODE", "CODEX_THREAD_ID", "CODEX_CI", "CODEX_SANDBOX", "GEMINI_CLI", "CURSOR_AGENT", "COPILOT_CLI", "COPILOT_AGENT_SESSION_ID",
    "OPENCODE", "AUGMENT_AGENT", "ANTIGRAVITY_AGENT", "AI_AGENT",
)

internal class UiCommand(
    private val env: Map<String, String>,
    private val home: DawrHome,
    private val providers: List<DeviceProvider>,
    private val clock: Clock,
    private val out: (String) -> Unit,
) : CliktCommand(name = "ui") {
    override fun help(context: Context) =
        "Shows the app in this terminal. It is for people: agents must never run it. To get a device that is held, an agent uses `dawr claim` with `--queue --ask`."

    override fun run() {
        agentVariables.firstOrNull { !env[it].isNullOrBlank() }?.let {
            refuse("`dawr ui` is for people, and an agent opened this shell: $it is set. To get a device that is held, use `dawr claim` with `--queue --ask \"REASON\"`.")
        }
        val terminal = TerminalUi.open() ?: refuse("`dawr ui` needs a terminal that it can draw in. `dawr status` prints the same as text.")
        val desk = Desk(home, providers, clock, System.getProperty("user.name"), Place.TERMINAL)
        terminal.run(desk, loginItem(), commandLink(), Updates(dawrVersion, home)).forEach(out)
    }

    private fun refuse(message: String): Nothing = throw CliktError(message, statusCode = ExitCode.USAGE.code)
}
