package dawr.core.discovery

import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import java.nio.file.Path

/** Android phones and emulators, running or not. */
class AdbProvider(
    private val adb: Path?,
    private val emulator: Path?,
    private val runner: CommandRunner,
) : DeviceProvider {
    override val name = "adb"
    override val kinds = setOf(DeviceKind.ANDROID_EMU, DeviceKind.ANDROID_REAL)

    override fun isAvailable() = adb != null

    override fun discover(): Discovery {
        val (emulators, phones) = AdbLine.parse(adb("devices", "-l")).partition { it.serial.startsWith("emulator-") }
        val warnings = mutableListOf<String>()
        val found = phones(phones, warnings)
        val running = emulators.mapNotNull { runningAvd(it, warnings) }
        // An emulator without a name may be any of the AVDs, so none can be called stopped.
        val stopped = if (running.size == emulators.size) stoppedAvds(running.mapNotNull { it.name }, warnings) else emptyList()
        return Discovery(found + running + stopped, warnings)
    }

    private fun phones(lines: List<AdbLine>, warnings: MutableList<String>): List<FoundDevice> =
        lines.sortedWith(compareBy({ it.state != DeviceState.ONLINE }, { it.wireless }))
            .mapNotNull { phone(it, warnings) }
            .distinctBy { it.id }

    private fun phone(line: AdbLine, warnings: MutableList<String>): FoundDevice? {
        val details = details(line)
        // A wireless serial is an address, and the same phone can also be on a cable.
        val serial = if (line.wireless) details?.serial else line.serial
        if (serial == null) {
            if (line.state == DeviceState.ONLINE) warnings += "cannot identify the phone at ${line.serial}"
            return null
        }
        return FoundDevice(
            id = "android:$serial",
            kind = DeviceKind.ANDROID_REAL,
            nativeId = line.serial,
            name = details?.model ?: line.model,
            os = details?.os,
            osNum = details?.apiLevel,
            state = line.state,
        )
    }

    private fun runningAvd(line: AdbLine, warnings: MutableList<String>): FoundDevice? {
        val avd = attempt { adb("-s", line.serial, "emu", "avd", "name") }?.lines()?.first()?.trim()
        if (avd == null || !avdName.matches(avd)) {
            warnings += "cannot read the AVD name of ${line.serial}"
            return null
        }
        val details = details(line)
        return FoundDevice("android:avd:$avd", DeviceKind.ANDROID_EMU, line.serial, avd, details?.os, details?.apiLevel, line.state)
    }

    private fun stoppedAvds(running: List<String>, warnings: MutableList<String>): List<FoundDevice> {
        if (emulator == null) return emptyList()
        val listed = try {
            runner.run(listOf("$emulator", "-list-avds"))
        } catch (failure: ToolFailedException) {
            warnings += "cannot list AVDs: ${failure.message}"
            return emptyList()
        }
        // The tool also prints log lines, which are never a valid AVD name.
        return listed.lines().map { it.trim() }.filter { avdName.matches(it) && it !in running }
            .map { FoundDevice("android:avd:$it", DeviceKind.ANDROID_EMU, it, it, null, null, DeviceState.SHUTDOWN) }
    }

    private class Details(val model: String?, val os: String?, val apiLevel: Int?, val serial: String?)

    private fun details(line: AdbLine): Details? {
        if (line.state != DeviceState.ONLINE) return null
        val script = listOf("ro.product.model", "ro.build.version.release", "ro.build.version.sdk", "ro.serialno").joinToString("; ") { "getprop $it" }
        val values = attempt { adb("-s", line.serial, "shell", script) }?.lines()?.map { it.trim().ifEmpty { null } } ?: return null
        return Details(
            model = values.getOrNull(0),
            os = values.getOrNull(1)?.let { "Android $it" },
            apiLevel = values.getOrNull(2)?.toIntOrNull(),
            serial = values.getOrNull(3),
        )
    }

    private fun adb(vararg args: String) = runner.run(listOf("$adb") + args)

    private fun attempt(block: () -> String): String? =
        try {
            block()
        } catch (_: ToolFailedException) {
            null
        }

    private companion object {
        val avdName = Regex("[A-Za-z0-9._-]+")
    }
}

/** One device line of `adb devices -l`. */
private class AdbLine(val serial: String, val state: DeviceState, val model: String?) {
    val wireless = ':' in serial || "._adb-tls-connect." in serial

    companion object {
        // A wireless serial can hold a space, so the known states mark where it ends.
        private val pattern = Regex(
            "(.+?)\\s+(device|offline|unauthorized|authorizing|connecting|no permissions|recovery|rescue|sideload|bootloader|host|detached)\\b(.*)",
        )
        private val modelField = Regex("\\bmodel:(\\S+)")

        fun parse(output: String): List<AdbLine> =
            output.lines().dropWhile { !it.startsWith("List of devices") }.drop(1)
                .mapNotNull { pattern.matchEntire(it.trim()) }
                .map { match ->
                    val (serial, state, fields) = match.destructured
                    AdbLine(serial, stateOf(state), modelField.find(fields)?.groupValues?.get(1)?.replace('_', ' '))
                }

        private fun stateOf(word: String) = when (word) {
            "device" -> DeviceState.ONLINE
            "unauthorized", "authorizing", "no permissions" -> DeviceState.UNAUTHORIZED
            else -> DeviceState.OFFLINE
        }
    }
}
