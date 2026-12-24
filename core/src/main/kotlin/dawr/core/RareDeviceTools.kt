package dawr.core

/** Tools for builds, tests and devices that only some projects use. */
internal val rareDeviceTools = mapOf(
    "tuist" to DeviceTool(null) { args -> asks(args) { tuistUsesDevice(args) } },
    "bazel" to bazel,
    "bazelisk" to bazel,
    "buck2" to DeviceTool(null) { args -> asks(args) { firstWord(args, setOf("--isolation-dir", "--oncall", "--client-metadata", "--setting", "-v", "--verbose")) == "install" } },
    "shorebird" to DeviceTool(null) { args ->
        asks(args) {
            firstWord(args, setOf("--local-engine-src-path", "--local-engine", "--local-engine-host")) == "preview" &&
                optionValue(args, setOf("--platform")) !in setOf("macos", "linux", "windows")
        }
    },
    // Without a command it runs the tests. The scheduler for Mesos has the same name.
    "marathon" to DeviceTool(null) { args ->
        asks(args) { firstWord(args, setOf("-m", "--marathonfile", "--analyticsTracking", "--bugsnag")) !in setOf("version", "parse") && "--master" !in args }
    },
    "applesimutils" to DeviceTool("ios") { args -> asks(args) { args.isNotEmpty() } },
    "gmtool" to DeviceTool("android") { args -> asks(args) { genymotionUsesDevice(plainWords(args, setOf("-t", "--timeout", "--format"))) } },
    "gmsaas" to DeviceTool("android") { args ->
        asks(args) { plainWords(args, setOf("--format")).let { it.firstOrNull() == "instances" && it.getOrNull(1) in setOf("stop", "adbdisconnect") } }
    },
    "axe" to DeviceTool("ios") { args -> asks(args) { axeUsesDevice(plainWords(args, setOf("--output", "--device-set"))) } },
    "cfgutil" to DeviceTool("ios") { args ->
        asks(args) {
            firstWord(args, setOf("-e", "--ecid", "-C", "--certificate", "-K", "--private-key", "--format")) !in
                setOf(null, "list", "list-devices", "list-backups", "help", "usage", "version")
        }
    },
    "iproxy" to DeviceTool("ios") { args -> asks(args) { firstWord(args, setOf("-u", "--udid", "-s", "--source")) != null } },
    "heimdall" to DeviceTool("android") { args ->
        asks(args) { firstWord(args) in setOf("flash", "download-pit", "close-pc-screen") || firstWord(args) == "print-pit" && "--file" !in args }
    },
    "gnirehtet" to DeviceTool("android", ::gnirehtetUsesDevice),
    "xcodebuildmcp" to mobileBuild,
    "mobilebuildmcp" to mobileBuild,
) + setOf(
    "ndk-gdb", "ndk-gdb.py", "record_android_trace", "heap_profile", "java_heap_dump", "cpu_profile",
    "app_profiler.py", "api_profiler.py", "run_simpleperf_on_device.py", "run_simpleperf_without_usb_connection.py",
    // `heap_profile host` looks at a program on this computer.
).associateWith { DeviceTool("android") { args -> asks(args) { "--launch-list" !in args && firstWord(args) != "host" } } }

private val bazel get() = DeviceTool("android") { args -> asks(args) { firstWord(args, bazelOptions) == "mobile-install" } }
private val bazelOptions = setOf("--bazelrc", "--output_base", "--output_user_root", "--host_jvm_args", "--server_javabase", "--max_idle_secs", "--digest_function")

private fun tuistUsesDevice(args: List<String>): Boolean {
    val words = plainWords(args, emptySet())
    return when (words.firstOrNull()) {
        "run" -> true
        "test" -> words.getOrNull(1) !in setOf("list", "show", "case", "module", "suite", "selective-testing", "xcode") &&
            args.none { it in setOf("--build-only", "--generate-only") } && !optionValue(args, setOf("--platform")).equals("macos", ignoreCase = true)
        "xcodebuild" -> deviceTool("xcodebuild")?.usesDevice(args) == true
        else -> false
    }
}

/** A device that is not running has no lease, so an agent may start one. */
private fun genymotionUsesDevice(words: List<String>) =
    words.firstOrNull() == "device" || words.firstOrNull() == "admin" && words.getOrNull(1) in setOf("stop", "stopall", "factoryreset", "delete")

/** The accessibility checker for web pages has the same name, and an address as its first word. */
private fun axeUsesDevice(words: List<String>) = words.firstOrNull() in axeCommands || words.take(2) == listOf("remote", "mirror")

private val axeCommands = (
    "tap type key key-sequence key-combo button touch slider swipe gesture drag draw batch serve hinge rotate split-view settings clipboard shutdown agent " +
        "describe-ui screenshot record-video stream-video displays mirror"
    ).split(" ").toSet()

internal fun gnirehtetUsesDevice(args: List<String>) =
    asks(args) { firstWord(args) in setOf("install", "uninstall", "reinstall", "run", "autorun", "start", "autostart", "stop", "restart", "tunnel") }

/** The server of the same name also has its tools as commands, such as `xcodebuildmcp simulator test`. */
private val mobileBuild get() = DeviceTool("ios") { args ->
    asks(args) {
        val (group, tool) = plainWords(args, setOf("--socket", "--log-level", "--style", "--file-path-render-style")).let { it.firstOrNull() to it.getOrNull(1) }
        when (group) {
            "ui-automation", "debugging", "logging" -> tool != null
            "simulator", "simulator-management", "device" -> tool != null && !tool.startsWith("get-") && tool !in mobileBuildQueries
            "xcode-ide" -> tool == "call-tool"
            else -> false
        }
    }
}
private val mobileBuildQueries = setOf("list", "build", "clean", "list-schemes", "show-build-settings", "discover-projects")
