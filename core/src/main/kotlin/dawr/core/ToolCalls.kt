package dawr.core

/**
 * A program that a command starts. [settings] are the `NAME=value` words in front of it. [shown] is how to write it, with
 * a launcher that it needs, such as `xcrun simctl list`.
 */
internal class ToolCall(val settings: List<String>, words: List<String>, val shown: List<String>) {
    /** Null when there are only settings. */
    val tool = words.firstOrNull()?.let(::toolName)
    val args = words.drop(1)
}

/** The first answer of [check] for the programs that this command starts, the outer ones first. */
internal fun <T : Any> ShellCommand.firstCall(launcher: List<String> = emptyList(), check: (ToolCall) -> T?): T? {
    val program = words.dropWhile { it in reserved || assignment.matches(it) }
    val call = ToolCall(words.dropLast(program.size), program, launcher + program)
    return check(call) ?: startedBy(call, input).firstNotNullOfOrNull { it.firstCall(launcherOf(call, it), check) }
}

private val assignment = Regex("[A-Za-z_][A-Za-z0-9_]*\\+?=.*", RegexOption.DOT_MATCHES_ALL)
private val reserved = setOf("if", "then", "elif", "else", "while", "until", "do", "!", "{", "}")
private val shells = setOf("sh", "bash", "zsh", "dash", "ksh")

/** These run a tool of the project or of Xcode, which often is not on PATH. */
private val launchers = setOf("xcrun", "fvm", "npx", "bunx", "npm", "pnpm", "yarn", "bun")

/** These run any command that follows their options. */
internal val wrappers = setOf(
    "env", "command", "exec", "nohup", "time", "sudo", "nice", "timeout", "gtimeout", "xargs", "parallel", "watch", "caffeinate", "stdbuf",
)

/** After one of these words in a wrapper, the name of a tool is only text. */
private val readers = setOf("grep", "egrep", "fgrep", "rg", "ag", "sed", "awk", "cat", "echo", "printf", "ls", "head", "tail", "which", "git")

/** Without the folder and the ending of a program. */
internal fun toolName(word: String) = word.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".exe").removeSuffix(".bat")

/** The first argument that is no option. The options in [withValue] take the word after them. */
internal fun firstWord(args: List<String>, withValue: Set<String> = emptySet()): String? = plainWords(args, withValue).firstOrNull()

internal fun plainWords(args: List<String>, withValue: Set<String>) = plainIndices(args, withValue).map { args[it] }

private fun plainIndices(args: List<String>, withValue: Set<String>) =
    args.indices.filter { !args[it].startsWith("-") && args.getOrNull(it - 1) !in withValue }

private fun startedBy(call: ToolCall, input: String?): List<ShellCommand> {
    val args = call.args
    return when (val tool = call.tool) {
        null -> emptyList()
        in shells -> shellCommands(shellScript(args, input).orEmpty())
        "eval" -> shellCommands(args.joinToString(" "))
        "find" -> args.indices.filter { args[it] in setOf("-exec", "-execdir", "-ok", "-okdir") }.map { ShellCommand(args.drop(it + 1)) }
        in launchers -> listOfNotNull(launched(tool, args)?.let { ShellCommand(args.drop(it)) })
        in wrappers -> listOfNotNull(wrapped(tool, args)?.let { start -> ShellCommand(args.drop(start)).also { it.input = input } })
        else -> emptyList()
    }
}

private fun launcherOf(call: ToolCall, started: ShellCommand) = if (call.tool in launchers) call.shown.dropLast(started.words.size) else emptyList()

private fun shellScript(args: List<String>, input: String?): String? {
    val script = args.indexOfFirst { it.startsWith("-") && !it.startsWith("--") && it.endsWith("c") }
    // With a file as its argument a shell does not read its input.
    return if (script >= 0) args.getOrNull(script + 1) else input.takeIf { args.all { it.startsWith("-") } }
}

private val xcrunOptions = setOf("--sdk", "-sdk", "--toolchain", "-toolchain")
internal val packageOptions = setOf("-p", "--package", "--filter", "-F", "-w", "--workspace", "--cwd", "--prefix", "-C", "--dir")

/** Where in [args] the tool of a launcher starts. */
private fun launched(launcher: String, args: List<String>): Int? {
    val plain = plainIndices(args, if (launcher == "xcrun") xcrunOptions else packageOptions)
    val first = plain.firstOrNull() ?: return null
    return when (launcher) {
        "xcrun" -> first.takeIf { args.none { it in setOf("-f", "--find", "-find") } }
        "npm" -> plain.getOrNull(1).takeIf { args[first] in setOf("exec", "x") }
        "pnpm", "yarn", "bun" -> if (args[first] in setOf("exec", "dlx", "x", "run")) plain.getOrNull(1) else first
        else -> first
    }
}

/** The options of the wrappers differ, so this looks for the first word that is worth a check. */
private fun wrapped(wrapper: String, args: List<String>): Int? {
    if (wrapper == "command" && args.firstOrNull() in setOf("-v", "-V")) return null
    val start = args.indexOfFirst { toolName(it).let { name -> name in readers || isKnown(name) } }
    return start.takeIf { it >= 0 && toolName(args[it]) !in readers }
}

private fun isKnown(tool: String) = tool == "dawr" || tool == "eval" || tool == "find" || tool in shells || tool in launchers || tool in wrappers || deviceTool(tool) != null
