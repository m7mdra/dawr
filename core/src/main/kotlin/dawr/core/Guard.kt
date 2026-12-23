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
private val questions = setOf("--version", "-version", "version", "--help", "-help", "-h", "help")

private fun denial(call: ToolCall): String? {
    val tool = call.tool
    if (call.settings.any(::setsHome) || tool != null && (tool in setters || isWrapper(tool)) && call.args.any(::setsHome)) {
        return "Do not set DAWR_HOME. It opens another ledger, where the leases of other agents do not show."
    }
    if (tool == null || call.args.size == 1 && call.args.single() in questions) return null
    if (tool == "dawr") return "`dawr add` is for people. Ask your user to register the device.".takeIf { firstWord(call.args) == "add" && "--help" !in call.args }
    val run = appRun(call)
    return when {
        run?.canName == false -> cannotName(call, run)
        run != null -> noLease(call, run.platform, " Name the device there ${howToName(call)}")
        else -> deviceTool(tool)?.takeIf { it.usesDevice(call.args) }?.let { noLease(call, it.platform) }
    }
}

private fun setsHome(word: String) = word.startsWith("DAWR_HOME=")

private fun noLease(call: ToolCall, platform: String?, hint: String = ""): String {
    val line = call.shown.joinToString(" ").replace(blanks, " ")
    // The event log keeps this sentence. The quotes show where a secret ends, and a cut must not split one.
    val words = call.shown.joinToString(" ") { if (needsQuotes.containsMatchIn(it)) quoted(it) else it }
    val command = shorten(hideSecrets(words.replace(blanks, " ")), SHOWN_CHARS)
    if (call.tool == "adb" && "kill-server" in call.args) return "`$command` cuts off every other agent. Do not run it."
    val starts = call.tool == "emulator" || call.tool == "simctl" && "boot" in call.args
    val then = if (starts) "dawr boot LEASE" else "dawr exec LEASE -- ${shorten(line, SHOWN_CHARS)}"
    val filter = platform?.let { " --platform $it" }.orEmpty()
    return "No lease for `$command`. Run `dawr claim$filter --owner \"YOUR NAME\" --purpose \"YOUR TASK\"`, then `$then`.$hint Do not work around this."
}

/** Not a variable, which means something else in quotes. */
private val needsQuotes = Regex("""[\s"'`;|&()\\]""")
private val blanks = Regex("\\s+")
private const val SHOWN_CHARS = 120
