package dawr.core

/** Other tools that can use a device. Most of them have many commands, so only a list, a build or a help text passes. */
internal val moreDeviceTools = mapOf(
    "fastboot" to DeviceTool("android") { args -> asks(args) { firstWord(args, setOf("-s", "--slot", "-S")) !in setOf(null, "devices", "help") } },
    "android" to DeviceTool("android") { args -> asks(args) { androidUsesDevice(androidWords(args)) } },
    "avdmanager" to DeviceTool("android") { args -> asks(args) { "delete" in args || "move" in args } },
    "bundletool" to DeviceTool("android", ::bundletoolUsesDevice),
    "java" to DeviceTool("android") { args -> after("-jar", args) { it.startsWith("bundletool") }?.let(::bundletoolUsesDevice) == true || after("-jar", args) { it.startsWith("gnirehtet") }?.let(::gnirehtetUsesDevice) == true },
    "xctrace" to DeviceTool("ios") { args -> asks(args) { firstWord(args) == "record" && optionValue(args, setOf("--device")) != null } },
    "ios" to goIos,
    "go-ios" to goIos,
    "pymobiledevice3" to DeviceTool("ios", ::pymobiledeviceUsesDevice),
    "tidevice" to DeviceTool("ios", ::tideviceUsesDevice),
    "python" to python,
    "python3" to python,
    "open" to DeviceTool("ios", ::opensSimulator),
    "objection" to DeviceTool(null) { args ->
        "--help" !in args && firstWord(args, objectionOptions) !in setOf(null, "patchapk", "patchipa", "signapk", "version")
    },
    "patrol" to DeviceTool(null) { args ->
        asks(args) { firstWord(args, setOf("-d", "--device")) in setOf("test", "develop", "drive") && optionValue(args, setOf("-d", "--device")) != "chrome" }
    },
    "detox" to DeviceTool(null) { args -> asks(args) { firstWord(args) in setOf("test", "recorder") } },
    "eas" to DeviceTool(null) { args -> asks(args) { firstWord(args) == "build:run" } },
    "cap" to capacitor,
    "capacitor" to capacitor,
    "ionic" to DeviceTool(null) { args -> asks(args) { plainWords(args, emptySet()).let { it.firstOrNull() in setOf("cap", "capacitor", "cordova") && it.getOrNull(1) in runs } } },
    "cordova" to DeviceTool(null) { args -> asks(args) { plainWords(args, emptySet()).let { it.firstOrNull() in runs && it.getOrNull(1) !in setOf("browser", "electron", "osx") } } },
    "ns" to nativeScript,
    "tns" to nativeScript,
    "dotnet" to DeviceTool(null, ::dotnetUsesDevice),
    "cargo" to DeviceTool(null) { args -> asks(args) { cargoUsesDevice(plainWords(args, emptySet())) } },
    "tauri" to DeviceTool(null) { args -> asks(args) { tauriUsesDevice(plainWords(args, emptySet())) } },
    "mobilecli" to DeviceTool(null) { args ->
        asks(args) { firstWord(args) !in setOf(null, "devices", "doctor", "version", "help", "completion", "server", "remote", "auth") }
    },
    "agent-device" to DeviceTool(null) { args ->
        val words = plainWords(args, setOf("--session", "--platform"))
        asks(args) {
            words.firstOrNull() !in setOf(null, "devices", "doctor", "version", "help", "capabilities", "auth", "connect", "disconnect", "plugins", "mcp") &&
                words.take(2) != listOf("device", "status") && optionValue(args, setOf("--platform")) !in setOf("web", "macos", "linux")
        }
    },
) + setOf("frida", "frida-trace", "frida-ps", "frida-kill", "frida-ls", "frida-pull", "frida-push", "frida-rm", "frida-discover", "frida-join").associateWith { DeviceTool(null, ::fridaUsesDevice) }

/** Tools with a name that is also an ordinary word. An argument such as `build.sh ios release` does not start one. */
internal val ordinaryWords = setOf("android", "ios", "java", "python", "python3", "open", "cap", "ns", "eas", "cargo", "dotnet", "marathon", "axe", "heap_profile", "java_heap_dump", "cpu_profile")

/** Help and lists use no device. */
internal fun asks(args: List<String>, usesDevice: () -> Boolean) = args.none { it in setOf("--help", "-h", "--version", "--list") } && usesDevice()

/** The arguments of the program that a runtime starts after [option], if its name fits. */
private fun after(option: String, args: List<String>, fits: (program: String) -> Boolean): List<String>? {
    val program = args.indexOf(option) + 1
    return args.drop(program + 1).takeIf { program > 0 && args.getOrNull(program)?.let { fits(toolName(it)) } == true }
}

internal fun androidWords(args: List<String>) = plainWords(args, setOf("--sdk", "--device"))

/** How to name the device in a command of the Android CLI that can take any. Null when it takes none, or only a name of an AVD that has to be there. */
internal fun howToNameInAndroid(args: List<String>): String? {
    val words = androidWords(args)
    return when {
        moreDeviceTools["android"]?.usesDevice(args) != true -> null
        words.first() == "emulator" -> "with `\"{device}\"` after `stop`.".takeIf { words[1] == "stop" }
        // The option belongs to `input`, not to the command after it.
        words.first() == "input" -> "with `--device=\"{device}\"` right after `input`."
        else -> "with `--device=\"{device}\"`."
    }
}

private fun androidUsesDevice(words: List<String>) = when (words.firstOrNull()) {
    "install", "run", "layout" -> true
    // This only reads a screenshot that is there already.
    "screen" -> words.getOrNull(1) != "resolve"
    "emulator" -> words.getOrNull(1) in setOf("start", "stop", "remove")
    "input" -> words.getOrNull(1) in setOf("tap", "text", "key", "swipe", "scroll")
    "device" -> words.getOrNull(1) == "hub"
    "profiler" -> words.getOrNull(1) in setOf("systemtrace", "leakcanary") || words.drop(1).take(2) in setOf(listOf("heapdump", "capture"), listOf("session", "terminate"))
    else -> false
}

private fun bundletoolUsesDevice(args: List<String>) = firstWord(args) in setOf("install-apks", "install-multi-apks") || "--connected-device" in args

/** Every script can have an argument `ios`, so only the commands of go-ios count. */
private val goIos get() = DeviceTool("ios") { args -> asks(args) { firstWord(args, setOf("--udid", "--address", "--rsd-port")) in goIosCommands } }

private val goIosCommands = (
    "activate apps assistivetouch ax batterycheck batteryregistry crash date debug devicename devicestate devmode diagnostics diskspace dproxy erase file " +
        "forward fsync httpproxy image info install instruments ip kill lang launch lockdown memlimitoff mobilegestalt ostrace pair pcap prepare profile ps " +
        "readpair reboot resetax resetlocation rsd runtest runwda runxctest screenshot setlocation setlocationgpx sign syslog sysmontap timeformat ui uninstall " +
        "voiceover webinspector wifi zoom"
    ).split(" ").toSet()

private fun pymobiledeviceUsesDevice(args: List<String>) = asks(args) { firstWord(args) !in setOf(null, "usbmux", "remote", "bonjour", "version", "install-completions") }

private fun tideviceUsesDevice(args: List<String>) = asks(args) { firstWord(args, setOf("-u", "--udid", "--socket")) !in setOf(null, "list", "version", "watch", "parse", "search") }

private val python get() = DeviceTool("ios") { args ->
    after("-m", args) { it == "pymobiledevice3" }?.let(::pymobiledeviceUsesDevice) == true || after("-m", args) { it == "tidevice" }?.let(::tideviceUsesDevice) == true
}

private fun opensSimulator(args: List<String>) = args.any { it.trimEnd('/').substringAfterLast('/').removeSuffix(".app").equals("Simulator", ignoreCase = true) || it == "com.apple.iphonesimulator" }

private val objectionOptions = setOf("-h", "--host", "-p", "--port", "-ah", "--api-host", "-ap", "--api-port", "-g", "--gadget", "-n", "--name", "-S", "--serial")

/** Frida works on this computer unless an option names a device. Single letters can stand together, as in `-Uf`. */
private fun fridaUsesDevice(args: List<String>) = asks(args) {
    args.any { it in setOf("--usb", "--remote", "--host", "-R", "-H") || Regex("-[A-Za-z]*U[A-Za-z]*").matches(it) } ||
        optionValue(args, setOf("-D", "--device")).let { it != null && it != "local" }
}

private val runs = setOf("run", "emulate")
private val capacitor get() = DeviceTool(null) { args -> asks(args) { firstWord(args) == "run" } }
private val nativeScript get() = DeviceTool(null) { args ->
    asks(args) { plainWords(args, emptySet()).let { it.firstOrNull() in setOf("run", "debug", "deploy", "test") && it.getOrNull(1) != "init" } }
}

private val target = Regex("(?:--?|/)(?:t|target)[:=](.*)", RegexOption.IGNORE_CASE)
private val mobileFramework = Regex(".*-(?:android|ios)[0-9.]*", RegexOption.IGNORE_CASE)

private fun dotnetUsesDevice(args: List<String>) = asks(args) {
    val targets = args.mapNotNull { target.matchEntire(it)?.groupValues?.get(1)?.lowercase() }.flatMap { it.split(';', ',') }
    val isMobile = optionValue(args, setOf("-f", "--framework"))?.let(mobileFramework::matches) == true
    targets.any { it in setOf("run", "install", "uninstall") } || isMobile && firstWord(args) in setOf("run", "test", "watch")
}

private fun cargoUsesDevice(all: List<String>): Boolean {
    val words = all.dropWhile { it.startsWith("+") }
    return when (words.firstOrNull()) {
        "apk", "android", "apple", "mobile", "dinghy" -> words.any { it in setOf("run", "test", "bench") }
        "tauri" -> tauriUsesDevice(words.drop(1))
        else -> false
    }
}

private fun tauriUsesDevice(words: List<String>) = words.firstOrNull() in setOf("android", "ios") && words.getOrNull(1) in setOf("dev", "run")
