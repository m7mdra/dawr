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

/** The commands of `tmux` that run or type something, with their options that take a value. */
private val tmuxCommands = mapOf(
    "new-session" to "cefFnstxy", "new-window" to "ceFnt", "split-window" to "ceFlpt", "respawn-pane" to "cet", "respawn-window" to "cet",
    "run-shell" to "cdt", "pipe-pane" to "t", "display-popup" to "bcdehsStTwxy", "if-shell" to "t", "send-keys" to "cNt",
)
private val tmuxAliases = mapOf(
    "new" to "new-session", "neww" to "new-window", "splitw" to "split-window", "respawnp" to "respawn-pane", "respawnw" to "respawn-window",
    "run" to "run-shell", "pipep" to "pipe-pane", "popup" to "display-popup", "if" to "if-shell", "send" to "send-keys", "display" to "display-message",
)
private val tmuxKeys = mapOf("enter" to "\n", "kpenter" to "\n", "c-m" to "\n", "c-j" to "\n", "space" to " ")

private fun startedByTmux(args: List<String>): List<ShellCommand> {
    val options = Options(args, "cfLST")
    var rest = options.rest
    return buildList {
        options['c']?.let { addAll(shellCommands(it)) }
        while (rest.isNotEmpty()) {
            val words = rest.takeWhile { it != ";" }
            rest = rest.drop(words.size + 1)
            if (words.isNotEmpty()) addAll(startedByTmuxCommand(words.first(), words.drop(1)))
        }
    }
}

private fun startedByTmuxCommand(word: String, args: List<String>): List<ShellCommand> {
    // The start of a name is enough for tmux.
    val name = tmuxAliases[word] ?: tmuxCommands.keys.firstOrNull { it.startsWith(word) }
    val words = Options(args, tmuxCommands[name] ?: return emptyList()).rest
    return when (name) {
        "send-keys" -> shellCommands(words.joinToString("") { tmuxKeys[it.lowercase()] ?: it })
        "if-shell" -> words.take(1).flatMap(::shellCommands) + words.drop(1).flatMap { command -> shellCommands(command).flatMap { startedByTmux(it.words) } }
        else -> program(words)
    }
}

/** A single word is a line for a shell. */
private fun program(words: List<String>) = if (words.size == 1) shellCommands(words.single()) else listOf(ShellCommand(words))

private fun startedByScreen(args: List<String>): List<ShellCommand> {
    val options = Options(args, "cehpsStTX", withSession = "rRx", words = setOf("-Logfile", "-ls", "-list", "-wipe"))
    return when (options['X']) {
        null, "screen", "exec" -> listOf(ShellCommand(options.rest))
        "stuff" -> shellCommands(withLines(options.rest.joinToString(" ")))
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

/**
 * The options before the words of a command. Letters can stand together, and the first one of [withValue] takes the rest
 * of its word or the next word. A letter of [withSession] and an option in [words] take only the next word.
 */
private class Options(args: List<String>, withValue: String, withSession: String = "", words: Set<String> = emptySet()) {
    private val values = mutableMapOf<Char, String>()
    val rest: List<String>

    init {
        var next = 0
        while (args.getOrNull(next)?.startsWith("-") == true) {
            val word = args[next++]
            if (word == "--") break
            val at = (1..word.lastIndex).firstOrNull { word[it] in withValue && word !in words }
            if (at != null) {
                values[word[at]] = word.drop(at + 1).ifEmpty { args.getOrNull(next++).orEmpty() }
            } else if ((word in words || word.any { it in withSession }) && args.getOrNull(next)?.startsWith("-") == false) {
                next++
            }
        }
        rest = args.drop(next)
    }

    operator fun get(option: Char): String? = values[option]
}
