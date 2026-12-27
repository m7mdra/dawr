package dawr.core

/**
 * Says why an agent may not run [command] in a shell, or returns null. It reads only the text, so it does not see what a
 * script does.
 */
fun denial(command: String): String? {
    if (ledgerFolder.containsMatchIn(command)) return "The ledger is not for agents. Use the `dawr` commands, such as `dawr status`."
    return try {
        shellCommands(command).firstNotNullOfOrNull { it.firstCall(check = ::denial) }
    } catch (tooDeep: NestedTooDeeplyException) {
        tooDeep.message
    }
}

private val ledgerFolder = Regex("(?<![\\w.-])\\.dawr(?![\\w.-])")

/** The commands that only a person may use, with what an agent does instead. */
private val forPeople = mapOf(
    "add" to "`dawr add` is for people. Ask your user to register the device.",
    "ui" to "`dawr ui` is for people. To get a device that somebody holds, use `dawr claim --device NAME --queue --ask \"REASON\"`.",
)
private val questions = setOf("--version", "-version", "version", "--help", "-help", "-h", "help")

private fun denial(call: ToolCall): String? {
    val tool = call.tool
    val movesLedger = call.settings.any(::setsHome) || tool != null && (tool in setters || isWrapper(tool) || tool in terminalTools) && call.args.any(::setsHome)
    // `tmux setenv DAWR_HOME /tmp/x`
    if (movesLedger || tool in terminalTools && "DAWR_HOME" in call.args.dropLast(1)) {
        return "Do not set DAWR_HOME. It opens another ledger, where the leases of other agents do not show."
    }
    if (tool == null || call.args.size == 1 && call.args.single() in questions) return null
    cutsOffEveryone(call)?.let { return it }
    if (tool == "dawr") return forPeople[firstWord(call.args)]?.takeIf { "--help" !in call.args }
    val run = appRun(call)
    return when {
        run?.canName == false -> cannotName(call, run)
        run != null -> noLease(call, run.platform, " Name the device there ${howToName(call)}")
        else -> deviceTool(tool)?.takeIf { it.usesDevice(call.args) }?.let {
            noLease(call, it.platform, howToNameDevice(call)?.let { how -> " Name the device there $how" }.orEmpty())
        }
    }
}

private fun setsHome(word: String) = word.startsWith("DAWR_HOME=")

private fun noLease(call: ToolCall, platform: String?, hint: String = ""): String {
    val command = shown(call)
    val then = if (startsDevice(call)) "dawr boot LEASE" else "dawr exec LEASE -- ${shorten(withQuotes(call), SHOWN_CHARS)}"
    val filter = platform?.let { " --platform $it" }.orEmpty()
    return "No lease for `$command`. Run `dawr claim$filter --owner \"YOUR NAME\" --purpose \"YOUR TASK\"`, then `$then`.$hint Do not work around this."
}

/** The event log keeps this. The quotes show where a secret ends, and a cut must not split one. */
internal fun shown(call: ToolCall) = shorten(hideSecrets(withQuotes(call)).replace(blanks, " "), SHOWN_CHARS)

/** An agent can copy this. Without the quotes, a part of the command would run on the computer. */
private fun withQuotes(call: ToolCall) = call.shown.joinToString(" ") { if (needsQuotes.containsMatchIn(it)) quoted(it) else it }

private fun startsDevice(call: ToolCall) = when (call.tool) {
    "emulator", "open" -> true
    "simctl", "mobilecli" -> "boot" in call.args
    "android" -> androidWords(call.args).take(2) == listOf("emulator", "start")
    "flutter" -> "emulators" in call.args
    else -> false
}

/** Not a variable or a pattern such as `*.apk`, which mean something else in quotes. */
private val needsQuotes = Regex("""^$|^#|[\s"'`;|&()<>\\]""")
private val blanks = Regex("\\s+")
private const val SHOWN_CHARS = 120
