package dawr.core.discovery

import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.nio.file.Path

/** iOS simulators, running or not. */
class SimctlProvider(
    private val xcrun: Path?,
    private val runner: CommandRunner,
    private val quickRunner: CommandRunner = runner,
) : DeviceProvider {
    override val name = "simctl"
    override val kinds = setOf(DeviceKind.IOS_SIM)

    override fun isAvailable() = runner.hasXcodeTool(xcrun, name)

    override fun discover(): Discovery =
        readJson(runner.run(listOf("$xcrun", "simctl", "list", "devices", "-j"))) { root ->
            val runtimes = requireNotNull(root.at("devices")).jsonObject
            Discovery(
                runtimes.flatMap { (runtime, simulators) ->
                    val version = iosRuntime.find(runtime)?.groupValues?.get(1)?.replace('-', '.') ?: return@flatMap emptyList()
                    simulators.jsonArray.map { it.jsonObject }.filter { it.text("isAvailable") == "true" }.mapNotNull { simulator(it, version) }
                },
            )
        }

    override fun boot(device: Device, log: Path): Long? {
        runner.run(listOf("$xcrun", "simctl", "boot", device.nativeId))
        return null
    }

    /** `bootstatus` blocks until the simulator has booted, so it gets only a short time. */
    override fun isReady(device: Device) =
        try {
            quickRunner.run(listOf("$xcrun", "simctl", "bootstatus", device.nativeId))
            true
        } catch (_: ToolFailedException) {
            false
        }

    private fun simulator(json: JsonObject, version: String): FoundDevice? {
        val udid = json.text("udid") ?: return null
        val state = when (json.text("state")) {
            "Booted" -> DeviceState.ONLINE
            "Shutdown" -> DeviceState.SHUTDOWN
            else -> DeviceState.OFFLINE
        }
        return FoundDevice("ios:$udid", DeviceKind.IOS_SIM, udid, json.text("name"), "iOS $version", majorVersion(version), state)
    }

    private companion object {
        val iosRuntime = Regex("\\.iOS-([0-9-]+)$")
    }
}

/** False without Xcode, where `xcrun` exists but finds no device tools. Throws when `xcrun` hangs. */
internal fun CommandRunner.hasXcodeTool(xcrun: Path?, tool: String): Boolean {
    if (xcrun == null) return false
    return try {
        run(listOf("$xcrun", "--find", tool))
        true
    } catch (failure: ToolFailedException) {
        if (failure.exitCode == null) throw failure
        false
    }
}
