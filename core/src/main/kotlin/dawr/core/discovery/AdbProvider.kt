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
        val warnings = mutableListOf<String>()
        // One device can have several lines. The best one comes first: online, then by cable or local port.
        val attached = AdbLine.parse(adb("devices", "-l"))
            .sortedWith(compareBy({ it.state != DeviceState.ONLINE }, { it.wireless }, { it.serial }))
            .mapNotNull { identify(it, warnings) }
            .distinctBy { it.id }
        // An unidentified device may be any of the AVDs, so none can be called stopped.
        val stopped = if (warnings.isEmpty()) stoppedAvds(attached.map { it.id }, warnings) else emptyList()
        return Discovery(attached + stopped, warnings)
    }

    private fun identify(line: AdbLine, warnings: MutableList<String>): FoundDevice? {
        val details = if (line.state == DeviceState.ONLINE) details(line) else null
        return if (line.localEmulator || details?.emulator == true) avd(line, details, warnings) else phone(line, details, warnings)
    }

    private fun avd(line: AdbLine, details: Details?, warnings: MutableList<String>): FoundDevice? {
        val avd = if (line.localEmulator) attempt { adb("-s", line.serial, "emu", "avd", "name") }?.lines()?.first()?.trim() else details?.avd
        if (avd == null || !avdName.matches(avd)) {
            warnings += "cannot read the AVD name of ${line.serial}"
            return null
        }
        return FoundDevice(avdId(avd), DeviceKind.ANDROID_EMU, line.serial, avd, details?.os, details?.apiLevel, line.state)
    }

    /** A phone goes by its hardware serial, because its address changes between cable and Wi-Fi. */
    private fun phone(line: AdbLine, details: Details?, warnings: MutableList<String>): FoundDevice? {
        val online = line.state == DeviceState.ONLINE
        val cableSerial = line.serial.takeUnless { line.wireless }
        val serial = if (online && details == null) null else details?.serial ?: cableSerial
        if (serial == null) {
            if (online) warnings += "cannot identify the phone at ${line.serial}"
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

    private fun stoppedAvds(attached: List<String>, warnings: MutableList<String>): List<FoundDevice> {
        if (emulator == null) return emptyList()
        val listed = try {
            runner.run(listOf("$emulator", "-list-avds"))
        } catch (failure: ToolFailedException) {
            warnings += "cannot list AVDs: ${failure.message}"
            return emptyList()
        }
        // The tool also prints log lines, which are never a valid AVD name.
        return listed.lines().map { it.trim() }.filter { avdName.matches(it) && avdId(it) !in attached }
            .map { FoundDevice(avdId(it), DeviceKind.ANDROID_EMU, it, it, null, null, DeviceState.SHUTDOWN) }
    }

    private class Details(
        val model: String?,
        val os: String?,
        val apiLevel: Int?,
        val serial: String?,
        val emulator: Boolean,
        val avd: String?,
    )

    /** Null when the device does not answer. */
    private fun details(line: AdbLine): Details? {
        val output = attempt { adb("-s", line.serial, "shell", properties.joinToString("; ") { "getprop $it" }) } ?: return null
        val values = properties.zip(output.lines().map { it.trim() }).toMap().filterValues { it.isNotEmpty() }
        return Details(
            model = values["ro.product.model"],
            os = values["ro.build.version.release"]?.let { "Android $it" },
            apiLevel = values["ro.build.version.sdk"]?.toIntOrNull(),
            serial = values["ro.serialno"]?.takeUnless { it == "unknown" },
            emulator = values["ro.hardware"] in setOf("ranchu", "goldfish"),
            avd = values["ro.boot.qemu.avd_name"] ?: values["ro.kernel.qemu.avd_name"],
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
        val properties = listOf(
            "ro.product.model",
            "ro.build.version.release",
            "ro.build.version.sdk",
            "ro.serialno",
            "ro.hardware",
            "ro.boot.qemu.avd_name",
            "ro.kernel.qemu.avd_name",
        )

        fun avdId(name: String) = "android:avd:$name"
    }
}

/** One device line of `adb devices -l`. */
private class AdbLine(val serial: String, val state: DeviceState, val model: String?) {
    val localEmulator = serial.startsWith("emulator-")
    val wireless = ':' in serial || "._adb" in serial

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
