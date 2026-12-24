package dawr.core

/** A tool that can use a device. [platform] is null when it has several. */
internal class DeviceTool(val platform: String?, val usesDevice: (args: List<String>) -> Boolean)

internal fun deviceTool(name: String) = deviceTools[name] ?: moreDeviceTools[name] ?: rareDeviceTools[name] ?: DeviceTool("ios", always).takeIf { usesIphone(name) }

/** The tools of libimobiledevice. `idevice_id` only lists. */
private fun usesIphone(tool: String) = tool.startsWith("idevice") && tool != "idevice_id"

/** Whether a word somewhere in a command names such a tool. */
internal fun isDeviceTool(name: String) = name !in ordinaryWords && deviceTool(name) != null

private val always = { _: List<String> -> true }

private val deviceTools = mapOf(
    "adb" to DeviceTool("android") { args -> firstWord(args, setOf("-s", "-t", "-H", "-P", "-L")) !in setOf(null, "devices", "version", "help") },
    "emulator" to DeviceTool("android") { args -> args.none { it in setOf("-list-avds", "-accel-check", "-webcam-list") || it.startsWith("-help") } },
    "scrcpy" to DeviceTool("android", always),
    "gradle" to DeviceTool("android", ::hasDeviceTask),
    "gradlew" to DeviceTool("android", ::hasDeviceTask),
    "simctl" to DeviceTool("ios") { args -> simctlWords(args).firstOrNull() !in setOf(null, "list", "help") },
    "devicectl" to DeviceTool("ios") { args -> firstWord(args, setOf("-t", "--timeout", "-j", "--json-output", "-l", "--log-output")) !in setOf(null, "list", "help") },
    "xcodebuild" to DeviceTool("ios") { args -> args.zipWithNext().any { (option, value) -> option == "-destination" && !value.startsWith("generic/") } },
    "ios-deploy" to DeviceTool("ios", always),
    "idb" to DeviceTool("ios", always),
    "flutter" to DeviceTool(null, ::flutterUsesDevice),
    "maestro" to DeviceTool(null, always),
)

internal fun simctlWords(args: List<String>) = plainWords(args, setOf("--set", "--profiles"))

private fun flutterUsesDevice(args: List<String>): Boolean {
    val device = optionValue(args, setOf("-d", "--device-id")) ?: args.firstOrNull { it.startsWith("-d") && it != "-d" }?.drop(2)
    // A browser belongs to nobody.
    if (args.any { it == "--help" || it == "-h" } || device in setOf("chrome", "edge", "web-server")) return false
    return when (firstWord(args, setOf("-d", "--device-id"))) {
        "run", "drive", "attach", "install", "logs", "screenshot" -> true
        "emulators" -> args.any { it.substringBefore('=') == "--launch" }
        "test" -> device != null || args.any { "integration_test" in it }
        else -> false
    }
}

/** The value of the first of these [options] that has one, also written as `--option=value`. */
internal fun optionValue(args: List<String>, options: Set<String>): String? = args.withIndex().firstNotNullOfOrNull { (index, arg) ->
    if (arg in options) args.getOrNull(index + 1)?.takeUnless { it.startsWith("-") }
    else arg.substringAfter('=', "").takeIf { it.isNotEmpty() && arg.substringBefore('=') in options }
}

private val gradleOptions = setOf("-x", "--exclude-task", "--tests", "-p", "--project-dir", "-b", "-c", "-I", "--init-script", "-g", "--gradle-user-home", "--console")
private val installTask = Regex("(un)?install[A-Z].*")
private val installsNoApp = Regex("install(.*Dist|.*Hooks?)")
private val buildsOnly = Regex("(assemble|compile|bundle|package|lint|process|merge|generate).*")

/** Gradle takes the first letters of a task as well, and these are the ones in use. */
private val shortTasks = setOf("cAT", "cDAT", "iD", "iDAT", "iR")

private fun hasDeviceTask(args: List<String>): Boolean {
    val tasks = plainWords(args, gradleOptions).map { it.substringAfterLast(':') }
    return args.none { it == "--dry-run" || it == "-m" } && tasks.firstOrNull() != "help" && tasks.any(::usesDevice)
}

private fun usesDevice(task: String) =
    task.startsWith("connected") || task in shortTasks || installTask.matches(task) && !installsNoApp.matches(task) || task.endsWith("AndroidTest") && !buildsOnly.matches(task)

/** A React Native or Expo command that starts an app. Without a named device it takes any, and Expo's dev server cannot name one. */
internal class AppRun(val platform: String, val canName: Boolean = true)

internal val appDeviceOptions = setOf("--device", "-d", "--deviceId", "--udid", "--simulator")

internal fun appRun(call: ToolCall): AppRun? {
    val args = call.args
    if (args.any { it == "--help" || it == "-h" }) return null
    return when (call.tool) {
        "react-native" -> when (firstWord(args)) {
            "run-android" -> AppRun("android")
            "run-ios" -> AppRun("ios")
            else -> null
        }
        "expo" -> when (firstWord(args)) {
            "run:android" -> AppRun("android")
            // This only builds.
            "run:ios" -> AppRun("ios").takeIf { optionValue(args, appDeviceOptions) != "generic" }
            null, "start" -> serverStart(args, android = setOf("--android", "-a"), ios = setOf("--ios", "-i"))
            else -> null
        }
        "npm", "pnpm", "yarn", "bun" -> appScript(packageIndices(args).map(args::get), appOptions(call))
        else -> null
    }
}

/** The options that reach the app's tool. */
internal fun appOptions(call: ToolCall) = if (call.tool == "npm") npmWords(call.args) else call.args

private fun serverStart(options: List<String>, android: Set<String>, ios: Set<String>) = when {
    options.any { it in android } -> AppRun("android", canName = false)
    options.any { it in ios } -> AppRun("ios", canName = false)
    else -> null
}

/** The names that React Native and Expo give to the scripts of a new project. */
private fun appScript(words: List<String>, options: List<String>): AppRun? {
    val name = if (words.firstOrNull() in setOf("run", "run-script")) words.getOrNull(1) else words.firstOrNull()
    return when (name) {
        "android", "ios" -> AppRun(name)
        "start" -> serverStart(options, android = setOf("--android"), ios = setOf("--ios"))
        else -> null
    }
}

internal fun howToName(call: ToolCall) =
    (if (call.tool == "npm") "after `--` " else "") + "with `--device \"{device}\"`, or with `--udid \"{device}\"` for React Native on iOS."

internal fun cannotName(call: ToolCall, run: AppRun) =
    "`${shown(call)}` opens the app on a device that you cannot choose. Use `expo run:${run.platform} --device \"{device}\"` with `dawr exec`."
