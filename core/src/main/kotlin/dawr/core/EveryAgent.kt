package dawr.core

/** Says that a [call] stops what every agent needs, or returns null. No lease allows that. */
internal fun cutsOffEveryone(call: ToolCall): String? {
    val reaches = when (call.tool) {
        "adb" -> firstWord(call.args, setOf("-s", "-t", "-H", "-P", "-L")) == "kill-server"
        "killall" -> killallReaches(call.args)
        "pkill" -> pkillReaches(call.args)
        "taskkill" -> call.args.any { isShared(it.removeSuffix(".exe")) }
        "gmsaas" -> plainWords(call.args, setOf("--format")).take(2) == listOf("adb", "stop")
        "gmtool" -> plainWords(call.args, setOf("-t", "--timeout", "--format")).take(2) == listOf("admin", "stopall")
        "launchctl" -> firstWord(call.args) in setOf("remove", "stop", "kill", "bootout", "kickstart", "unload") && call.args.any { "CoreSimulator" in it || "usbmuxd" in it }
        "osascript" -> call.args.any { ("\"Simulator\"" in it || "com.apple.iphonesimulator" in it) && Regex("\\bquit\\b").containsMatchIn(it) }
        else -> false
    }
    return if (reaches) "`${shown(call)}` cuts off every other agent. Do not run it. Stop your own process by its id." else null
}

/** The folders of the Android SDK that Android Studio uses on macOS and on Linux. */
private val sdks = listOf("/Library/Android/sdk", "/Android/Sdk")

/** The command lines of what all devices share, and of tools that every agent runs. */
private val shared = listOf("adb -L tcp:5037 fork-server server --reply-fd 4") + sdks.flatMap { sdk ->
    listOf(
        "$sdk/platform-tools/adb logcat",
        "$sdk/platform-tools/adb -s emulator-5554 shell am instrument -w",
        "$sdk/emulator/emulator -avd Pixel_7",
        "$sdk/emulator/qemu/darwin-aarch64/qemu-system-aarch64 -avd Pixel_7",
        "$sdk/emulator/qemu/linux-x86_64/qemu-system-x86_64-headless -avd Pixel_7",
    )
} + listOf(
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
    if (args.any { it in setOf("-P", "--parent", "-g", "--pgroup", "-s", "--session") }) return false
    val pattern = plainWords(args, setOf("-G", "-U", "-u", "-t", "-F", "--signal", "--euid", "--uid", "--group", "--terminal", "--pidfile")).firstOrNull() ?: return false
    val letters = args.mapNotNull { longOptions[it] ?: it.takeIf(Regex("-[a-z]+")::matches) }.joinToString("")
    val wholeLine = 'f' in letters
    val lines = shared.map { if (wholeLine) it else nameOf(it) }
    // -v stops everything that does not match.
    if ('v' in letters) return lines.any { !finds(pattern, it) }
    val patterns = when {
        'x' in letters -> listOf("^(?:$pattern)$")
        wholeLine -> upToTool(withoutFolder(pattern))
        else -> listOf(pattern)
    }
    return patterns.any { one -> lines.any { finds(if ('i' in letters) "(?i)$one" else one, it) } }
}

private val longOptions = mapOf("--full" to "f", "--ignore-case" to "i", "--exact" to "x", "--inverse" to "v")

/** Without the home folder, or the folder of an SDK in another place, which the lines in [shared] do not have. */
private fun withoutFolder(pattern: String) =
    pattern.replace(Regex("""^\^?(?:~|\$\{?\w+\}?|/(?:Users|home)/[^/\s]+)(?=/)"""), "")
        .replace(Regex("""^\^?/\S*(?=/(?:platform-tools/|emulator/(?:emulator|qemu)))"""), "")

/** The pattern, and each part of it that ends with the name of a tool. What follows can be the name of any device. */
private fun upToTool(pattern: String): List<String> {
    // `[a]db` finds adb, but not the pkill itself.
    val plain = pattern.replace(Regex("""\[(\w)]"""), "$1")
    return listOf(plain) + toolName.findAll(plain).map { plain.take(it.range.last + 1) }.map { part ->
        part + ")".repeat(maxOf(0, part.count { it == '(' } - part.count { it == ')' }))
    }
}

private val toolName = Regex("(?i)(?:adb|avd|emulator|qemu|simulator)(?![a-z])")

private fun finds(pattern: String, text: String) = runCatching { Regex(pattern).containsMatchIn(text) }.getOrElse { pattern in text }
