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
internal fun <T : Any> ShellCommand.firstCall(launcher: List<String> = emptyList(), depth: Int = 0, check: (ToolCall) -> T?): T? {
    if (depth == DEEPEST) throw NestedTooDeeplyException()
    val program = words.dropWhile { it in reserved || assignment.matches(it) }
    val settings = words.dropLast(program.size)
    // A variable can hold a tool with its options.
    val parts = program.take(1).flatMap { if (deviceTool(toolName(it)) == null) it.trim().split(blanks) else listOf(it) } + program.drop(1)
    val call = ToolCall(settings, parts, launcher + parts)
    return check(call) ?: startedBy(call, input).firstNotNullOfOrNull { it.command.firstCall(it.launcher, depth + 1, check) }
}

private val blanks = Regex("\\s+")
private val shells = setOf("sh", "bash", "zsh", "dash", "ksh")

/** These run a tool of the project or of Xcode, which often is not on PATH. */
internal val launchers = setOf("xcrun", "fvm", "npx", "bunx", "npm", "pnpm", "yarn", "bun")

/** Runs the command that follows its options. [withValue] take the next word, and [operands] words come in front of the command. */
private class Wrapper(val withValue: Set<String> = emptySet(), val operands: Int = 0, val joinsWords: Boolean = false)

private val wrappers = mapOf(
    "env" to Wrapper(setOf("-u", "--unset", "-C", "--chdir", "-P")),
    "command" to Wrapper(),
    "coproc" to Wrapper(),
    "unbuffer" to Wrapper(),
    "exec" to Wrapper(setOf("-a")),
    "nohup" to Wrapper(),
    "setsid" to Wrapper(),
    "spawn" to Wrapper(setOf("-ignore")),
    "arch" to Wrapper(),
    "caffeinate" to Wrapper(setOf("-t", "-w")),
    "stdbuf" to Wrapper(setOf("-i", "-o", "-e")),
    "time" to Wrapper(setOf("-f", "--format", "-o", "--output")),
    "nice" to Wrapper(setOf("-n", "--adjustment")),
    "sudo" to Wrapper(setOf("-u", "--user", "-g", "--group", "-h", "--host", "-p", "--prompt", "-C", "-D", "--chdir", "-R", "-T", "-U", "-r", "-t")),
    "timeout" to Wrapper(setOf("-s", "--signal", "-k", "--kill-after"), operands = 1),
    "gtimeout" to Wrapper(setOf("-s", "--signal", "-k", "--kill-after"), operands = 1),
    "script" to Wrapper(setOf("-t", "-T"), operands = 1),
    "xargs" to Wrapper(setOf("-I", "-J", "-R", "-S", "-n", "--max-args", "-P", "--max-procs", "-L", "-s", "--max-chars", "-E", "-d", "--delimiter", "-a", "--arg-file")),
    "parallel" to Wrapper(setOf("-j", "--jobs", "-a", "--arg-file", "-C", "--colsep", "-I", "-n", "-N", "-L", "-P", "-S") + setOf("--joblog", "--results", "--timeout", "--delay", "--retries"), joinsWords = true),
    "watch" to Wrapper(setOf("-n", "--interval"), joinsWords = true),
)

internal fun isWrapper(tool: String) = tool in wrappers

/** npm packages with another name than their tool. */
private val packages = mapOf(
    "@expo/cli" to "expo",
    "@react-native-community/cli" to "react-native",
    "@capacitor/cli" to "cap",
    "@ionic/cli" to "ionic",
    "@tauri-apps/cli" to "tauri",
    "eas-cli" to "eas",
    "nativescript" to "ns",
)

/** Without the folder, the version of a package and the ending of a program. A variable without a known value goes by its name. */
internal fun toolName(word: String): String {
    unknownVariable.matchEntire(word)?.let { return it.groupValues[1].lowercase() }
    packages[word.take(1) + word.drop(1).substringBefore('@')]?.let { return it }
    val name = word.substringAfterLast('/').substringAfterLast('\\')
    return (name.take(1) + name.drop(1).substringBefore('@')).removeSuffix(".exe").removeSuffix(".bat")
}

private val unknownVariable = Regex("\\$\\{?([A-Za-z_]+)}?")

/** The first argument that is no option. The options in [withValue] take the word after them. */
internal fun firstWord(args: List<String>, withValue: Set<String> = emptySet()): String? = plainWords(args, withValue).firstOrNull()

internal fun plainWords(args: List<String>, withValue: Set<String>) = plainIndices(args, withValue).map { args[it] }

private fun plainIndices(args: List<String>, withValue: Set<String>) =
    args.indices.filter { !args[it].startsWith("-") && args.getOrNull(it - 1) !in withValue }

/** The words for a package manager, without `workspace NAME`, which only chooses the folder. */
internal fun packageIndices(args: List<String>) =
    plainIndices(args, packageOptions).let { plain -> if (plain.firstOrNull()?.let(args::get) == "workspace") plain.drop(2) else plain }

/** npm takes the options in front of `--` for itself and passes on the rest. */
internal fun npmWords(args: List<String>) = plainWords(args.takeWhile { it != "--" }, packageOptions) + args.dropWhile { it != "--" }.drop(1)

/** A command inside another one. [launcher] is what it needs in front. */
private class Started(val command: ShellCommand, val launcher: List<String> = emptyList())

private fun startedBy(call: ToolCall, input: String?): List<Started> {
    val args = call.args
    return when (val tool = call.tool) {
        null -> emptyList()
        in shells -> startedByShell(args, input)
        "eval" -> started(args.joinToString(" "))
        "trap" -> started(args.firstOrNull().orEmpty())
        "function" -> listOf(Started(ShellCommand(args.drop(1))))
        "find" -> startedByFind(args)
        "perl" -> listOfNotNull(startedByPerl(args))
        "mise", "bundle", "bundler", "uv", "uvx" -> startedByRunner(tool, call)
        in launchers -> listOfNotNull(launched(tool, call))
        in wrappers -> wrapped(tool, args, input)
        in terminalTools -> startedInTerminal(tool, args, input).map { Started(it) }
        "send", "exp_send" -> typedByExpect(args).map { Started(it) }
        else -> when {
            isScript(tool) -> listOfNotNull(startedByScript(call))
            tool.startsWith("python") -> listOfNotNull(startedByPython(call))
            else -> emptyList()
        }
    }
}

private fun isScript(tool: String) = tool.endsWith(".sh")

/** Such as `accept-dialogs.sh adb install app.apk`. */
private fun startedByScript(call: ToolCall): Started? {
    val start = call.args.indexOfFirst { word -> toolName(word).let { isDeviceTool(it) || it in shells || it in launchers || it in wrappers } }
    return if (start < 0) null else Started(ShellCommand(call.args.drop(start)), call.shown.dropLast(call.args.size - start))
}

/** Such as `python3 app_profiler.py -p com.example.app`. */
private fun startedByPython(call: ToolCall): Started? {
    val script = plainIndices(call.args, setOf("-W", "-X")).firstOrNull() ?: return null
    if (call.args.take(script).any { it == "-m" || it == "-c" } || deviceTool(toolName(call.args[script])) == null) return null
    return Started(ShellCommand(call.args.drop(script)), call.shown.dropLast(call.args.size - script))
}

private val miseOptions = setOf("-C", "--cd", "-E", "--env", "-j", "--jobs")
/** The options of `uv run` and `uvx` that take a value. The help of uv leaves out the last four. */
private val uvOptions = (
    "--allow-insecure-host -b --build-constraints -c -C --cache-dir --color --config-file --config-setting --config-settings-package " +
        "--constraints --default-index --directory --env-file --exclude-newer --exclude-newer-package --extra --extra-index-url -f --find-links " +
        "--fork-strategy --from --group -i --index --index-strategy --index-url --keyring-provider --link-mode --no-binary-package " +
        "--no-build-isolation-package --no-build-package --no-editable-package --no-extra --no-group --no-sources-package --only-group --overrides -p " +
        "-P --package --prerelease --project --python --python-platform --refresh-package --reinstall-package --resolution --torch-backend " +
        "--upgrade-group --upgrade-package -w --with --with-editable --with-requirements " +
        "--config-settings --python-fetch --python-preference --trusted-host"
    ).split(" ").toSet()

/** These start a command with the tools of a project, such as `mise exec node@24 -- npm test`. */
private fun startedByRunner(tool: String, call: ToolCall): List<Started> {
    val args = call.args
    val plain = plainIndices(args, if (tool == "mise") miseOptions else if (tool.startsWith("bundle")) setOf("--gemfile") else uvOptions)
    val words = plain.map(args::get)
    val start = when (tool) {
        "mise" -> if (words.firstOrNull() in setOf("exec", "x")) {
            optionValue(args.takeWhile { it != "--" }, setOf("-c", "--command"))?.let { return started(it) }
            (args.indexOf("--") + 1).takeIf { it > 0 }
        } else null
        "bundle", "bundler" -> plain.getOrNull(1).takeIf { words.firstOrNull() in setOf("exec", "e", "ex", "exe") }
        "uvx" -> plain.firstOrNull()
        // The name of a module after `-m` also works as a command.
        else -> if (words.firstOrNull() == "run") plain.getOrNull(1) else plain.getOrNull(2).takeIf { words.take(2) == listOf("tool", "run") }
    }
    return listOfNotNull(start?.let { Started(ShellCommand(args.drop(it)), call.shown.dropLast(args.size - it)) })
}

private fun started(script: String) = shellCommands(script).map { Started(it) }

private val takesWord = Regex("[-+][A-Za-z]*[oO]|--rcfile|--init-file")

/** Single letters can stand together, as in `-lc`. */
private fun has(letter: Char, options: List<String>) = options.any { it.startsWith("-") && !it.startsWith("--") && letter in it }

private fun startedByShell(args: List<String>, input: String?): List<Started> {
    var start = 0
    while (args.getOrNull(start)?.let { it.startsWith("-") || it.startsWith("+") } == true) start += if (takesWord.matches(args[start])) 2 else 1
    val options = args.take(start)
    val operands = args.drop(start)
    return when {
        has('c', options) -> started(operands.firstOrNull().orEmpty())
        operands.isEmpty() || has('s', options) -> started(input.orEmpty())
        // With a file as its argument a shell does not read its input.
        else -> listOf(Started(ShellCommand(operands))).filter { toolName(operands.first()).let { isScript(it) || isDeviceTool(it) } }
    }
}

private fun startedByFind(args: List<String>): List<Started> {
    val rest = args.iterator()
    return buildList {
        while (rest.hasNext()) {
            if (rest.next() !in setOf("-exec", "-execdir", "-ok", "-okdir")) continue
            add(Started(ShellCommand(rest.asSequence().takeWhile { it != ";" && it != "+" }.toList())))
        }
    }
}

/** `perl -e 'alarm shift; exec @ARGV' 600 COMMAND` stands in for `timeout`, which macOS does not have. */
private fun startedByPerl(args: List<String>): Started? {
    val script = args.indexOf("-e") + 1
    if (script == 0 || "exec" !in args.getOrNull(script).orEmpty()) return null
    return Started(ShellCommand(args.drop(script + 1).dropWhile { word -> word.all { it.isDigit() } }))
}

internal val findOptions = setOf("-f", "--find", "-find")
private val xcrunOptions = setOf("--sdk", "-sdk", "--toolchain", "-toolchain")
internal val packageOptions = setOf("-p", "--package", "--filter", "-F", "-w", "--workspace", "--cwd", "--prefix", "-C", "--dir")

private fun launched(launcher: String, call: ToolCall): Started? {
    val args = call.args
    if (launcher == "npm") return npmWords(args).takeIf { it.firstOrNull() in setOf("exec", "x") }?.let { Started(ShellCommand(it.drop(1)), listOf("npm", "exec", "--")) }
    val plain = if (launcher == "xcrun") plainIndices(args, xcrunOptions) else packageIndices(args)
    val first = plain.firstOrNull() ?: return null
    val start = when (launcher) {
        "xcrun" -> first.takeIf { args.none { it in findOptions } }
        "pnpm", "yarn", "bun" -> if (args[first] in setOf("exec", "dlx", "x", "run")) plain.getOrNull(1) else first
        else -> first
    }
    return start?.let { Started(ShellCommand(args.drop(it)), call.shown.dropLast(args.size - it)) }
}

private fun wrapped(tool: String, args: List<String>, input: String?): List<Started> {
    if (tool == "command" && args.firstOrNull() in setOf("-v", "-V")) return emptyList()
    val wrapper = wrappers.getValue(tool)
    var start = 0
    while (args.getOrNull(start)?.startsWith("-") == true) start += if (args[start] in wrapper.withValue) 2 else 1
    val command = args.drop(start + wrapper.operands)
    if (wrapper.joinsWords) return started(command.dropWhile { it == ":::" }.joinToString(" "))
    return listOf(Started(ShellCommand(command).also { it.document = input }))
}
