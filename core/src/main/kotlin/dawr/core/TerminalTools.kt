package dawr.core

/** These run a command in a terminal of their own, or type one there. */
internal val terminalTools = setOf("tmux", "screen", "expect")

internal fun startedInTerminal(tool: String, args: List<String>, input: String?): List<ShellCommand> = when (tool) {
    "tmux" -> startedByTmux(args)
    "screen" -> startedByScreen(args)
    else -> startedByExpect(args, input)
}

/** What an expect script types, such as `send "adb shell\r"`. */
internal fun typedByExpect(args: List<String>) = shellCommands(withLines(args.lastOrNull().orEmpty()))

private val tmuxWindows = setOf(
    "new-session", "new", "new-window", "neww", "split-window", "splitw", "respawn-pane", "respawnp", "respawn-window", "respawnw",
    "run-shell", "run", "pipe-pane", "pipep",
)
private val tmuxKeys = mapOf("Enter" to "\n", "KPEnter" to "\n", "C-m" to "\n", "C-j" to "\n", "Space" to " ")

private fun startedByTmux(args: List<String>): List<ShellCommand> {
    var rest = afterOptions(args, "cfLST")
    return buildList {
        while (rest.isNotEmpty()) {
            val words = rest.takeWhile { it != ";" }
            rest = rest.drop(words.size + 1)
            when (words.firstOrNull()) {
                in tmuxWindows -> addAll(program(afterOptions(words.drop(1), "ceFlnpstxy")))
                "send-keys", "send" -> addAll(shellCommands(afterOptions(words.drop(1), "Nt").joinToString("") { tmuxKeys[it] ?: it }))
            }
        }
    }
}

/** A single word is a line for a shell. */
private fun program(words: List<String>) = if (words.size == 1) shellCommands(words.single()) else listOf(ShellCommand(words))

private const val SCREEN_OPTIONS = "ceghprRsStTx"

private fun startedByScreen(args: List<String>): List<ShellCommand> {
    val rest = afterOptions(args, SCREEN_OPTIONS, last = "-X")
    if (args.getOrNull(args.size - rest.size - 1) != "-X") return listOf(ShellCommand(rest))
    val words = rest.drop(1)
    return when (rest.firstOrNull()) {
        "stuff" -> shellCommands(withLines(words.joinToString(" ")))
        "screen", "exec" -> listOf(ShellCommand(afterOptions(words, SCREEN_OPTIONS)))
        else -> emptyList()
    }
}

private fun startedByExpect(args: List<String>, input: String?): List<ShellCommand> {
    val scripts = args.indices.filter { args[it] == "-c" }.mapNotNull { args.getOrNull(it + 1) }
    // With a file as its argument it does not read its input.
    return scripts.ifEmpty { listOfNotNull(input).filter { args.all { it.startsWith("-") } } }.flatMap(::shellCommands)
}

private val newLine = Regex("""\\[nr]|\\01[25]|\^[MJ]""")

/** `screen` and `expect` have their own ways to write the Enter key. */
private fun withLines(text: String) = text.replace(newLine, "\n")

/** The words after the options, or after [last]. Letters can stand together, and one of [withValue] at the end takes the next word, as in `-dmS NAME`. */
private fun afterOptions(args: List<String>, withValue: String, last: String? = null): List<String> {
    var start = 0
    while (args.getOrNull(start)?.startsWith("-") == true) {
        if (args[start] == last) return args.drop(start + 1)
        start += if (args[start].last() in withValue) 2 else 1
    }
    return args.drop(start)
}
