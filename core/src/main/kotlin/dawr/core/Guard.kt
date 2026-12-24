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
    cutsOffEveryone(call)?.let { return it }
    if (tool == "dawr") return "`dawr add` is for people. Ask your user to register the device.".takeIf { firstWord(call.args) == "add" && "--help" !in call.args }
    val run = appRun(call)
    return when {
        run?.canName == false -> cannotName(call, run)
        run != null -> noLease(call, run.platform, " Name the device there ${howToName(call)}")
        else -> deviceTool(tool)?.takeIf { it.usesDevice(call.args) }?.let {
            val how = if (tool == "android") howToNameInAndroid(call.args) else null
            noLease(call, it.platform, how?.let { " Name the device there $how" }.orEmpty())
        }
    }
}

private fun setsHome(word: String) = word.startsWith("DAWR_HOME=")

private fun noLease(call: ToolCall, platform: String?, hint: String = ""): String {
    val line = call.shown.joinToString(" ").replace(blanks, " ")
    val command = shown(call)
    val then = if (startsDevice(call)) "dawr boot LEASE" else "dawr exec LEASE -- ${shorten(line, SHOWN_CHARS)}"
    val filter = platform?.let { " --platform $it" }.orEmpty()
    return "No lease for `$command`. Run `dawr claim$filter --owner \"YOUR NAME\" --purpose \"YOUR TASK\"`, then `$then`.$hint Do not work around this."
}

/** The event log keeps this. The quotes show where a secret ends, and a cut must not split one. */
internal fun shown(call: ToolCall): String {
    val words = call.shown.joinToString(" ") { if (needsQuotes.containsMatchIn(it)) quoted(it) else it }
    return shorten(hideSecrets(words).replace(blanks, " "), SHOWN_CHARS)
}

private fun startsDevice(call: ToolCall) = when (call.tool) {
    "emulator", "open" -> true
    "simctl", "mobilecli" -> "boot" in call.args
    "android" -> androidWords(call.args).take(2) == listOf("emulator", "start")
    "flutter" -> "emulators" in call.args
    else -> false
}

/** Not a variable, which means something else in quotes. */
private val needsQuotes = Regex("""[\s"'`;|&()\\]""")
private val blanks = Regex("\\s+")
private const val SHOWN_CHARS = 120
