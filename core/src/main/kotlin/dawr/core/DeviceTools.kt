package dawr.core

/** A tool that can use a device. [platform] is null when it has several. */
internal class DeviceTool(val platform: String?, val usesDevice: (args: List<String>) -> Boolean)

internal fun deviceTool(name: String) = deviceTools[name] ?: if (name.startsWith("idevice")) DeviceTool("ios", always) else null

private val always = { _: List<String> -> true }

private val deviceTools = mapOf(
    "adb" to DeviceTool("android") { args -> firstWord(args, setOf("-s", "-t", "-H", "-P", "-L")) !in setOf(null, "devices", "version", "help") },
    "emulator" to DeviceTool("android") { args -> args.none { it in setOf("-list-avds", "-accel-check") || it.startsWith("-help") } },
    "scrcpy" to DeviceTool("android", always),
    "gradle" to DeviceTool("android", ::hasDeviceTask),
    "gradlew" to DeviceTool("android", ::hasDeviceTask),
    "simctl" to DeviceTool("ios") { args -> simctlWords(args).firstOrNull() !in setOf(null, "list", "help") },
    "devicectl" to DeviceTool("ios") { args -> firstWord(args) !in setOf(null, "list", "help") },
    "xcodebuild" to DeviceTool("ios") { args -> args.zipWithNext().any { (option, value) -> option == "-destination" && !value.startsWith("generic/") } },
    "ios-deploy" to DeviceTool("ios", always),
    "idb" to DeviceTool("ios", always),
    "flutter" to DeviceTool(null, ::flutterUsesDevice),
    "maestro" to DeviceTool(null, always),
)

internal fun simctlWords(args: List<String>) = plainWords(args, setOf("--set"))

private fun flutterUsesDevice(args: List<String>): Boolean {
    val device = optionValue(args, setOf("-d", "--device-id"))
    // A browser belongs to nobody.
    if (args.any { it == "--help" || it == "-h" } || device in setOf("chrome", "edge", "web-server")) return false
    return when (firstWord(args, setOf("-d", "--device-id"))) {
        "run", "drive", "attach", "install" -> true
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

private fun hasDeviceTask(args: List<String>) = plainWords(args, gradleOptions).map { it.substringAfterLast(':') }.any { task ->
    task.startsWith("connected") || installTask.matches(task) && !installsNoApp.matches(task) || task.endsWith("AndroidTest") && !buildsOnly.matches(task)
}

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
            null, "start" -> when {
                args.any { it == "--android" || it == "-a" } -> AppRun("android", canName = false)
                args.any { it == "--ios" || it == "-i" } -> AppRun("ios", canName = false)
                else -> null
            }
            else -> null
        }
        "npm" -> plainWords(args, packageOptions).takeIf { it.firstOrNull() in setOf("run", "run-script") }?.getOrNull(1)?.let(::appScript)
        "pnpm", "yarn", "bun" -> plainWords(args, packageOptions).let { if (it.firstOrNull() == "run") it.drop(1) else it }.firstOrNull()?.let(::appScript)
        else -> null
    }
}

/** The names that React Native and Expo give to the scripts of a new project. */
private fun appScript(name: String) = if (name == "android" || name == "ios") AppRun(name) else null

internal const val HOW_TO_NAME = "with `--device {device}`, or with `--udid {device}` for React Native on iOS."

internal fun cannotName(call: ToolCall, run: AppRun) =
    "`${call.shown.joinToString(" ")}` opens the app on a device that you cannot choose. Use `expo run:${run.platform} --device {device}` with `dawr exec`."
