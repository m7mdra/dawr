package dawr.core

/** Says why [command] would reach a device other than [mine], or returns null. */
fun otherDeviceIn(command: List<String>, mine: Device, known: List<Device>): String? =
    namedDevice(command, mine, known) ?: adbChoice(command, mine)

private fun namedDevice(command: List<String>, mine: Device, known: List<Device>): String? {
    val others = known.filter { it.id != mine.id }
        .flatMap { device -> listOfNotNull(device.id, device.nativeId.takeIf { isAddress(device) }).map { it to device } }
        .filterNot { (text, _) -> text.equals(mine.nativeId, ignoreCase = true) }
    return others.firstOrNull { (text, _) -> command.any { names(it, text) } }
        ?.let { (text, device) -> "$text is ${device.id}, which this lease does not cover." }
}

/** The native id of a stopped AVD is its name, and a computer has any text. Both can be ordinary words. */
private fun isAddress(device: Device) = when (device.kind) {
    DeviceKind.ANDROID_EMU -> device.nativeId != device.name
    DeviceKind.DESKTOP -> false
    else -> true
}

private fun names(argument: String, id: String) =
    Regex("(?<![A-Za-z0-9._-])${Regex.escape(id)}(?![A-Za-z0-9._-])", RegexOption.IGNORE_CASE).containsMatchIn(argument)

// A part of a command line, also inside a quoted shell string. Separators end a command.
private val token = Regex("[;&|()<>\n]|[^\\s;&|()<>\"'`]+")
private val adbName = Regex("(?:.*[/\\\\])?adb(?:\\.exe)?")
private val withValue = setOf("-H", "-P", "-L", "--one-device")

/** adb options before its command choose the device, and they win over ANDROID_SERIAL. */
private fun adbChoice(command: List<String>, mine: Device): String? {
    val tokens = command.flatMap { argument -> token.findAll(argument).map { it.value } }
    return tokens.indices.filter { adbName.matches(tokens[it]) }
        .firstNotNullOfOrNull { choice(tokens.drop(it + 1), mine) }
}

private fun choice(options: List<String>, mine: Device): String? {
    val rest = options.iterator()
    while (rest.hasNext()) {
        val option = rest.next()
        when {
            !option.startsWith("-") -> return null
            option == "-d" || option == "-e" || option.startsWith("-t") -> return "adb $option can pick another device. The lease already sets ANDROID_SERIAL."
            option.startsWith("-s") -> {
                val serial = option.drop(2).ifEmpty { if (rest.hasNext()) rest.next() else return null }
                if (serial !in setOf(mine.nativeId, mine.id.removePrefix("android:")) && !serial.startsWith("$")) return "adb -s $serial does not name the device of this lease."
            }
            option in withValue && rest.hasNext() -> rest.next()
        }
    }
    return null
}
