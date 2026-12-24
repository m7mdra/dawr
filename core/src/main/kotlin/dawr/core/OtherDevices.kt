package dawr.core

/** Says why [command] would reach a device other than [mine], or returns null. */
fun otherDeviceIn(command: List<String>, mine: Device, known: List<Device>): String? =
    try {
        namedDevice(command, mine, known) ?: adbChoice(command, mine) ?: ShellCommand(command).firstCall { freeChoice(it, mine, known) }
    } catch (tooDeep: NestedTooDeeplyException) {
        tooDeep.message
    }

/** Tools that take any device when nothing names one. */
private fun freeChoice(call: ToolCall, mine: Device, known: List<Device>): String? {
    cutsOffEveryone(call)?.let { return it }
    if (call.tool == "cfgutil") return ecidChoice(call, mine)
    otherPlatform(call, mine)?.let { return it }
    if (call.tool == "simctl") return simulatorChoice(call.args, mine, known)
    if (call.tool == "android") return androidChoice(call, mine, known)
    if (call.tool in setOf("flutter", "patrol", "maestro")) return crossPlatformChoice(call, mine)
    if (call.tool == "applesimutils") return filterChoice(call, mine)
    if (call.tool == "marathon") return everyDevice(call, mine, known)
    if (call.tool == "gmtool" && deviceTool("gmtool")?.usesDevice(call.args) == true && "--all" in call.args) {
        return "`${shown(call)}` uses every running device. Leave out `--all`, and name the leased one."
    }
    val run = appRun(call) ?: return null
    val device = optionValue(appOptions(call), appDeviceOptions)
    return when {
        !run.canName -> cannotName(call, run)
        device != null && isLeased(device, mine) -> null
        else -> "`${shown(call)}` can use another device. Name the leased one ${howToName(call)}"
    }
}

/** A variable counts, because `dawr exec` sets those of the leased device. The id of a computer is any text, which can match a phone. */
private fun isLeased(name: String, mine: Device) = mine.kind != DeviceKind.DESKTOP && name.equals(mine.nativeId, ignoreCase = true) || name.startsWith("$")

/** These tools take a device that is connected, and with some options every one. */
private fun crossPlatformChoice(call: ToolCall, mine: Device): String? {
    val how = howToNameDevice(call) ?: return null
    val names = when (call.tool) {
        "flutter" -> listOfNotNull(flutterDevice(call.args))
        "patrol" -> patrolDevices(call.args)
        else -> maestroDevices(call.args)
    }
    // Only the flow says that it runs in a browser.
    val inBrowser = if (call.tool == "maestro") " For a flow in the browser, use `maestro -p web`." else ""
    return when {
        names.isNotEmpty() && names.all { isLeased(it, mine) } -> null
        mine.kind != DeviceKind.DESKTOP -> "`${shown(call)}` can use another device. Name the leased one $how$inBrowser"
        call.tool == "maestro" -> "`${shown(call)}` can use a phone or a simulator, and this lease covers none.$inBrowser"
        else -> "`${shown(call)}` can use another device. Name the computer, for example with `-d macos`."
    }
}

/** Without a device of its platform, a tool such as adb takes one that somebody else can hold. */
private fun otherPlatform(call: ToolCall, mine: Device): String? {
    val platform = appRun(call)?.platform ?: call.tool?.let(::deviceTool)?.takeIf { it.usesDevice(call.args) }?.platform ?: return null
    if (platform == mine.kind.platform || mine.kind == DeviceKind.DESKTOP && buildsForMac(call)) return null
    if (mine.kind == DeviceKind.DESKTOP && call.tool == "xcodebuild") {
        return "`${shown(call)}` can use a phone or a simulator, and this lease covers none. For the computer, use `-destination 'platform=macOS'`."
    }
    return "`${shown(call)}` works on ${if (platform == "android") "Android" else "iOS"} devices, and this lease covers none."
}

private fun buildsForMac(call: ToolCall) =
    call.tool == "xcodebuild" && call.args.zipWithNext().filter { (option, _) -> option == "-destination" }
        .all { (_, value) -> value.startsWith("generic/") || "platform=macOS" in value }

private fun simulatorChoice(args: List<String>, mine: Device, known: List<Device>): String? {
    val (command, target) = simctlWords(args).let { it.firstOrNull() to it.getOrNull(1) }
    return when {
        command == "list" -> null
        target == "booted" -> "`booted` can be another simulator. Name the leased one with \"{device}\"."
        target == "all" -> "`simctl $command all` reaches every simulator. Name the leased one with \"{device}\"."
        known.any { it.kind == DeviceKind.IOS_SIM && it.name == target && it.id != mine.id } -> "`$target` is another simulator. Name the leased one with \"{device}\"."
        else -> null
    }
}

/** Without a filter it takes every simulator. */
private fun filterChoice(call: ToolCall, mine: Device): String? {
    val id = optionValue(call.args, setOf("--byId", "--byID", "--byUDID"))
    if (deviceTool("applesimutils")?.usesDevice(call.args) != true || id != null && isLeased(id, mine)) return null
    return "`${shown(call)}` can use another simulator. Name the leased one with `--byId \"{device}\"`."
}

private val everyIphone = Regex("--foreach|-[A-Za-z]*f[A-Za-z]*")

/** Without an ECID it takes the first device, and some of its commands erase it. */
private fun ecidChoice(call: ToolCall, mine: Device): String? {
    if (deviceTool("cfgutil")?.usesDevice(call.args) != true) return null
    if (mine.kind != DeviceKind.IOS_REAL) return "`${shown(call)}` works on iPhones and iPads, and this lease covers none."
    val ecid = ecidOf(mine)
    val given = call.args.mapIndexedNotNull { index, arg ->
        if (arg in setOf("-e", "--ecid")) call.args.getOrNull(index + 1) else arg.takeIf { it.startsWith("--ecid=") }?.substringAfter('=')
    }
    val isMine = given.isNotEmpty() && given.all { it.startsWith("$") || ecid == null || number(it) == ecid }
    if (isMine && call.args.none(everyIphone::matches)) return null
    val option = "--ecid" + ecid?.let { " 0x" + it.toString(16).uppercase() }.orEmpty()
    return "`${shown(call)}` can use another device. Name the leased one with `$option`, and do not use `-f`."
}

/** The second part of the UDID. An older device has a UDID without parts, which does not tell. */
private fun ecidOf(device: Device) = device.nativeId.substringAfter('-', "").toLongOrNull(16)

private fun number(text: String) = if (text.startsWith("0x", ignoreCase = true)) text.drop(2).toLongOrNull(16) else text.toLongOrNull()

/** Marathon has no option for the device. */
private fun everyDevice(call: ToolCall, mine: Device, known: List<Device>): String? {
    if (deviceTool("marathon")?.usesDevice(call.args) != true || mine.kind.platform != "android") return null
    val other = known.firstOrNull { it.id != mine.id && it.kind.platform == "android" && it.state == DeviceState.ONLINE } ?: return null
    return "`${shown(call)}` uses every connected device, also ${other.id}, which this lease does not cover. Run the tests with another tool."
}

/**
 * The Android CLI takes any device when nothing names one. It also takes the name of an AVD. That can be an ordinary word,
 * so only the places that name a device count.
 */
private fun androidChoice(call: ToolCall, mine: Device, known: List<Device>): String? {
    // The rest is for the build system.
    val args = call.args.takeWhile { it != "--" }
    val words = androidWords(args)
    val name = when {
        words.firstOrNull() != "emulator" -> optionValue(args, setOf("--device"))
        words.getOrNull(1) in setOf("start", "stop", "remove") -> words.getOrNull(2)
        else -> null
    }
    // Not the name of the device, because a phone can be called like an AVD.
    val isMine = name != null && (name.equals(mine.nativeId, ignoreCase = true) || name == mine.id.removePrefix("android:avd:") || name.startsWith("$"))
    if (isMine) return null
    known.firstOrNull { it.kind == DeviceKind.ANDROID_EMU && it.id != mine.id && it.name.equals(name, ignoreCase = true) }?.let { return notCovered(it.name.orEmpty(), it) }
    return howToNameInAndroid(args)?.let { "`${shown(call)}` can use another device. Name the leased one $it" }
}

private fun namedDevice(command: List<String>, mine: Device, known: List<Device>): String? {
    val others = known.filter { it.id != mine.id }
        .flatMap { device -> listOfNotNull(device.id, device.nativeId.takeIf { isAddress(device) }).map { it to device } }
        .filterNot { (text, _) -> text.equals(mine.nativeId, ignoreCase = true) }
    return others.firstOrNull { (text, _) -> command.any { names(it, text) } }
        ?.let { (text, device) -> notCovered(text, device) }
}

private fun notCovered(name: String, device: Device) = "$name is ${device.id}, which this lease does not cover."

/** The native id of a stopped AVD is its name, and a computer has any text. Both can be ordinary words. */
private fun isAddress(device: Device) = when (device.kind) {
    DeviceKind.ANDROID_EMU -> device.nativeId != device.name
    DeviceKind.DESKTOP -> false
    else -> true
}

/** Also right after a short option, as in `-dSERIAL`. */
private fun names(argument: String, id: String) =
    Regex("(?<![A-Za-z0-9._-])(?:-[A-Za-z])?${Regex.escape(id)}(?![A-Za-z0-9._-])", RegexOption.IGNORE_CASE).containsMatchIn(argument)

// A part of a command line, also inside a quoted shell string. Separators end a command.
private val token = Regex("[;&|()<>\n]|[^\\s;&|()<>\"'`]+")
private val adbName = Regex("(?:.*[/\\\\])?adb(?:\\.exe)?")
private val withValue = setOf("-H", "-P", "-L")
private val transport = Regex("-t\\d*")

/** adb options before its command choose the device, and they win over ANDROID_SERIAL. */
private fun adbChoice(command: List<String>, mine: Device): String? {
    val tokens = command.flatMap { argument -> token.findAll(argument.replace("\\\n", " ")).map { it.value } }
    return tokens.indices.filter { adbName.matches(tokens[it]) }
        .firstNotNullOfOrNull { choice(tokens.drop(it + 1), mine) }
}

private fun choice(options: List<String>, mine: Device): String? {
    val rest = options.iterator()
    while (rest.hasNext()) {
        val option = rest.next()
        when {
            !option.startsWith("-") -> return null
            option == "-d" || option == "-e" || transport.matches(option) -> return "adb $option can pick another device. The lease already sets ANDROID_SERIAL."
            option.startsWith("-s") || option == "--one-device" -> {
                val name = if (option.startsWith("-s")) "-s" else option
                val serial = option.removePrefix(name).ifEmpty { if (rest.hasNext()) rest.next() else return null }
                if (serial !in setOf(mine.nativeId, mine.id.removePrefix("android:")) && !serial.startsWith("$")) return "adb $name $serial does not name the device of this lease."
            }
            option in withValue && rest.hasNext() -> rest.next()
        }
    }
    return null
}
