package dawr.core.discovery

import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.nio.file.Path
import kotlin.io.path.readText

/** iPhones and iPads. Xcode is moving their fields under `properties`, so each one is read from both places. */
class DevicectlProvider(private val xcrun: Path?, private val runner: CommandRunner) : DeviceProvider {
    override val name = "devicectl"
    override val kinds = setOf(DeviceKind.IOS_REAL)

    override fun isAvailable() = runner.hasXcodeTool(xcrun, name)

    override fun discover(): Discovery = RunningTools.ofThisProcess.withTempFile { file ->
        runner.run(listOf("$xcrun", "devicectl", "list", "devices", "--json-output", "$file"))
        readJson(file.readText()) { root ->
            Discovery(requireNotNull(root.at("result", "devices")).jsonArray.mapNotNull { device(it.jsonObject) })
        }
    }

    private fun device(json: JsonObject): FoundDevice? {
        val reality = json.text("properties", "hardware", "fidelity") ?: json.text("hardwareProperties", "reality")
        if (reality == "simulated" || json.text("visibilityClass") == "simulators") return null
        val platform = json.text("properties", "hardware", "osPlatform") ?: json.text("hardwareProperties", "platform")
        if (platform !in setOf("iOS", "iPadOS")) return null
        val udid = json.text("properties", "hardware", "udid") ?: json.text("hardwareProperties", "udid") ?: return null
        val version = json.text("properties", "software", "osVersionNumber", "stringValue") ?: json.text("deviceProperties", "osVersionNumber")
        return FoundDevice(
            id = "ios:$udid",
            kind = DeviceKind.IOS_REAL,
            nativeId = udid,
            name = json.text("properties", "state", "name") ?: json.text("deviceProperties", "name"),
            os = version?.let { "iOS $it" },
            osNum = majorVersion(version),
            state = state(json),
        )
    }

    private fun state(json: JsonObject): DeviceState {
        val pairing = json.text("properties", "connection", "pairingState") ?: json.text("connectionProperties", "pairingState")
        val tunnel = json.text("properties", "connection", "state") ?: json.text("connectionProperties", "tunnelState")
        val transport = json.text("properties", "connection", "transportType") ?: json.text("connectionProperties", "transportType")
        return when {
            pairing != "paired" -> DeviceState.UNAUTHORIZED
            // A reachable device can have no tunnel yet, because devicectl opens it on demand.
            tunnel == "unavailable" || transport == null -> DeviceState.OFFLINE
            else -> DeviceState.ONLINE
        }
    }
}
