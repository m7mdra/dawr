package dawr.core.discovery

import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import dawr.core.mapAtOnce
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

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
        val problems = Problems()
        // One device can have several lines. The best one comes first: online, then by cable or local port.
        val lines = AdbLine.parse(adb("devices", "-l"))
            .sortedWith(compareBy({ it.state != DeviceState.ONLINE }, { it.wireless }, { it.serial }))
        val identified = lines.zip(lines.mapAtOnce { line -> Problems().let { identify(line, it) to it } })
            .associate { (line, answer) -> line to answer.first.also { problems += answer.second } }
        val clones = clones(identified, problems)
        val attached = identified.values.filterNotNull().filter { it.id !in clones }.distinctBy { it.id }
        val hiddenAvd = identified.any { (line, device) -> line.local && device == null }
        val stopped = if (hiddenAvd) emptyList() else stoppedAvds(attached.map { it.id }, problems)
        return Discovery(attached + stopped, problems.warnings, problems.unanswered)
    }

    override fun isAtItsAddress(device: Device) = identify(AdbLine(device.nativeId, DeviceState.ONLINE, null), Problems())?.id == device.id

    override fun boot(device: Device, log: Path): Long? {
        if (emulator == null) throw ToolFailedException("the `emulator` tool is missing")
        return startDetached(listOf("$emulator", "-avd", device.name), log)
    }

    override fun isReady(device: Device): Boolean {
        val line = AdbLine.parse(adb("devices", "-l")).filter { it.state == DeviceState.ONLINE }
            .mapAtOnce { line -> line.takeIf { avdName(it)?.let(::avdId) == device.id } }.firstNotNullOfOrNull { it } ?: return false
        return attempt { adb("-s", line.serial, "shell", "getprop sys.boot_completed") }?.trim() == "1"
    }

    override fun clear(device: Device, since: Instant): List<String> {
        if (!isAtItsAddress(device)) throw ToolFailedException("it does not answer")
        val running = AndroidProcesses.parse(adb("-s", device.nativeId, "shell", AndroidProcesses.QUESTION))
        val left = running.startedWithin(Duration.between(since, Instant.now())) ?: return emptyList()
        adb("-s", device.nativeId, "shell", left.command)
        return left.names
    }

    private class Problems {
        val warnings = mutableListOf<String>()
        val unanswered = mutableSetOf<String>()

        fun noAnswer(address: String, warning: String) {
            warnings += warning
            unanswered += address
        }

        operator fun plusAssign(other: Problems) {
            warnings += other.warnings
            unanswered += other.unanswered
        }
    }

    /** Ids that more than one phone on a cable reports. Nothing tells which phone a lease on them would mean. */
    private fun clones(identified: Map<AdbLine, FoundDevice?>, problems: Problems): Set<String> {
        val onCable = identified.filter { (line, device) -> device?.kind == DeviceKind.ANDROID_REAL && line.state == DeviceState.ONLINE && !line.wireless }
        val clones = onCable.values.filterNotNull().groupBy { it.id }.filterValues { it.size > 1 }
        clones.forEach { (id, phones) ->
            problems.warnings += "${phones.joinToString(" and ") { it.nativeId }} report the same serial ${id.removePrefix("android:")}"
            problems.unanswered += identified.values.filterNotNull().filter { it.id == id }.map { it.nativeId }
        }
        return clones.keys
    }

    private fun identify(line: AdbLine, problems: Problems): FoundDevice? {
        val details = if (line.state == DeviceState.ONLINE) details(line) else null
        return if (line.emulatorPort || details?.emulator == true) avd(line, details, problems) else phone(line, details, problems)
    }

    private fun avdName(line: AdbLine) =
        if (line.emulatorPort) attempt { adb("-s", line.serial, "emu", "avd", "name") }?.lines()?.first()?.trim() else null

    private fun avd(line: AdbLine, details: Details?, problems: Problems): FoundDevice? {
        val avd = avdName(line) ?: details?.avd
        if (avd == null || !avdPattern.matches(avd)) {
            problems.noAnswer(line.serial, "cannot read the AVD name of ${line.serial}")
            return null
        }
        return FoundDevice(avdId(avd), DeviceKind.ANDROID_EMU, line.serial, avd, details?.os, details?.apiLevel, line.state)
    }

    /** A phone goes by its hardware serial, because its address changes between cable and Wi-Fi. */
    private fun phone(line: AdbLine, details: Details?, problems: Problems): FoundDevice? {
        val online = line.state == DeviceState.ONLINE
        val serial = if (online) details?.serial else line.serial.takeUnless { line.wireless }
        if (serial == null) {
            if (online) problems.noAnswer(line.serial, "cannot identify the phone at ${line.serial}")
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

    private fun stoppedAvds(attached: List<String>, problems: Problems): List<FoundDevice> {
        if (emulator == null) return emptyList()
        val listed = try {
            runner.run(listOf("$emulator", "-list-avds"))
        } catch (failure: ToolFailedException) {
            problems.warnings += "cannot list AVDs: ${failure.message}"
            return emptyList()
        }
        // The tool also prints log lines, which are never a valid AVD name.
        return listed.lines().map { it.trim() }.filter { avdPattern.matches(it) && avdId(it) !in attached }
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

    /** Null when the device does not answer. Without its hardware nothing tells an emulator from a phone. */
    private fun details(line: AdbLine): Details? {
        val output = attempt { adb("-s", line.serial, "shell", properties.joinToString("; ") { "getprop $it" }) } ?: return null
        val values = properties.zip(output.lines().map { it.trim() }).toMap().filterValues { it.isNotEmpty() }
        val hardware = values["ro.hardware"] ?: return null
        return Details(
            model = values["ro.product.model"],
            os = values["ro.build.version.release"]?.let { "Android $it" },
            apiLevel = values["ro.build.version.sdk"]?.toIntOrNull(),
            serial = values["ro.serialno"]?.takeUnless { it == "unknown" },
            emulator = hardware in setOf("ranchu", "goldfish"),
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
        val avdPattern = Regex("[A-Za-z0-9._-]+")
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
    val emulatorPort = serial.startsWith("emulator-")

    /** An emulator of this machine can hide behind these. */
    val local = emulatorPort || listOf("127.0.0.1:", "localhost:", "[::1]:").any(serial::startsWith)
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
