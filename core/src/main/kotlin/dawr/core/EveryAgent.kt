package dawr.core

/** Says that a [call] stops what every agent needs, or returns null. No lease allows that. */
internal fun cutsOffEveryone(call: ToolCall): String? {
    val reaches = when (call.tool) {
        "adb" -> firstWord(call.args, setOf("-s", "-t", "-H", "-P", "-L")) == "kill-server"
        "killall" -> killallReaches(call.args)
        "pkill" -> pkillReaches(call.args)
        "taskkill" -> call.args.any { isShared(it.removeSuffix(".exe")) }
        "launchctl" -> firstWord(call.args) in setOf("remove", "stop", "kill", "bootout", "kickstart", "unload") && call.args.any { "CoreSimulator" in it || "usbmuxd" in it }
        "osascript" -> call.args.any { "\"Simulator\"" in it && Regex("\\bquit\\b").containsMatchIn(it) }
        else -> false
    }
    return if (reaches) "`${shown(call)}` cuts off every other agent. Do not run it. Stop your own process by its id." else null
}

/** The command lines of what all devices share, and of tools that every agent runs. */
private val shared = listOf(
    "adb -L tcp:5037 fork-server server --reply-fd 4",
    "/sdk/platform-tools/adb logcat",
    "/sdk/emulator/emulator -avd Pixel_7",
    "/sdk/emulator/qemu/darwin-aarch64/qemu-system-aarch64 -avd Pixel_7",
    "/sdk/emulator/qemu/linux-x86_64/qemu-system-x86_64-headless -avd Pixel_7",
    "/Applications/Xcode.app/Contents/Developer/Applications/Simulator.app/Contents/MacOS/Simulator",
    "/Library/Developer/PrivateFrameworks/CoreSimulator.framework/Versions/A/XPCServices/com.apple.CoreSimulator.CoreSimulatorService.xpc/Contents/MacOS/com.apple.CoreSimulator.CoreSimulatorService",
    "launchd_sim /data/var/run/launchd_bootstrap.plist",
    "/System/Library/PrivateFrameworks/MobileDevice.framework/Versions/A/Resources/usbmuxd -launchd",
)

private fun nameOf(line: String) = line.substringBefore(' ').substringAfterLast('/')

private fun isShared(name: String) = shared.any { nameOf(it).equals(name, ignoreCase = true) }

private fun killallReaches(args: List<String>): Boolean {
    // -s only shows what it would do, and -l lists the signals.
    if ("-s" in args || "-l" in args) return false
    val names = plainWords(args, setOf("-u", "-t", "-c")) + listOfNotNull(optionValue(args, setOf("-c")))
    return names.any { name -> isShared(name.substringAfterLast('/')) || "-m" in args && shared.any { finds(name, nameOf(it)) } }
}

private fun pkillReaches(args: List<String>): Boolean {
    // These reach only the processes of one parent, group or session.
    if (args.any { it in setOf("-P", "--parent", "-g", "--pgroup", "-s", "--session", "-l") }) return false
    val pattern = plainWords(args, setOf("-G", "-U", "-u", "-t", "-F", "--signal", "--euid", "--uid", "--group", "--terminal", "--pidfile")).firstOrNull() ?: return false
    val letters = args.filter { Regex("-[a-z]+").matches(it) }.joinToString("")
    val exact = if ('x' in letters) "^(?:$pattern)$" else pattern
    return shared.any { finds(if ('i' in letters) "(?i)$exact" else exact, if ('f' in letters || "--full" in args) it else nameOf(it)) }
}

private fun finds(pattern: String, text: String) = runCatching { Regex(pattern).containsMatchIn(text) }.getOrElse { pattern in text }
