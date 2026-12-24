package dawr.cli

import dawr.core.DeviceKind
import dawr.core.DeviceKind.DESKTOP
import dawr.core.DeviceKind.IOS_REAL
import dawr.core.DeviceKind.IOS_SIM
import dawr.core.DeviceUse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The tools that Claude Code sends to the guard. JavaScript reads this pattern as well. */
internal const val DEVICE_TOOLS =
    "mcp__.*(__mobile_|[Xx]code|[Mm]obile[Bb]uild|[Ii][Oo][Ss][-_][Ss]im|__ui_|[Mm]aestro|[Aa]ppium|__DeviceInteraction|__launch_app)"

/**
 * The devices that a tool of an MCP server uses, or null when it uses none. The settings of the user name the server, so
 * a tool with a name that only one server has counts under every server. An unknown tool of these servers uses a device.
 */
internal fun deviceUse(name: String, input: JsonObject): DeviceUse? {
    if (!name.startsWith("mcp__")) return null
    val tool = name.substringAfterLast("__")
    val server = name.removePrefix("mcp__").substringBeforeLast("__", "").lowercase().replace('_', '-')
    return when {
        tool.startsWith("mobile_") -> mobileMcp(tool, input)
        "xcodebuild" in server || "mobilebuild" in server -> mobileBuild(tool, input)
        "xcode" in server || tool.startsWith("DeviceInteraction") -> xcode(tool, input)
        "appium" in server || tool.startsWith("appium_") -> appium(tool, input)
        "maestro" in server -> maestro(tool, input)
        "ios-sim" in server || tool in simulatorTools -> iosSimulator(tool, input)
        tool == "launch_app" && ("dart" in server || "flutter" in server) -> flutterLaunch(input)
        else -> null
    }
}

private fun mobileMcp(tool: String, input: JsonObject): DeviceUse? {
    if (tool.endsWith("_remote_device")) return null
    return devicesIn(input).toSet().takeIf { it.isNotEmpty() }?.let { DeviceUse(it) }
}

/** Also in the steps of a batch. */
private fun devicesIn(input: JsonElement): List<String> = when (input) {
    is JsonObject -> listOfNotNull(input["device"].text()) + input.values.flatMap(::devicesIn)
    is JsonArray -> input.flatMap(::devicesIn)
    else -> emptyList()
}

/** XcodeBuildMCP has the name MobileBuildMCP since version 2.7.1. */
private fun mobileBuild(tool: String, input: JsonObject): DeviceUse? {
    val names = input.names("simulatorId", "deviceId")
    val onlyName = names.isEmpty() && "simulatorName" in input
    return when {
        tool == "xcode_ide_call_tool" -> xcode(input["remoteTool"].text().orEmpty(), input["arguments"].asObject())
        // The later calls use this device and do not name it.
        tool == "session_set_defaults" && names.isEmpty() && !onlyName -> null
        tool != "session_set_defaults" && (tool in buildTools || buildPrefixes.any(tool::startsWith) || buildSuffixes.any(tool::endsWith)) -> null
        names.isNotEmpty() -> DeviceUse(names)
        else -> DeviceUse(kinds = setOf(if (tool.endsWith("_device")) IOS_REAL else IOS_SIM), parameter = "`simulatorId`".takeIf { onlyName })
    }
}

private val buildTools = setOf("list_sims", "list_devices", "list_schemes", "build_sim", "build_device", "clean", "show_build_settings", "discover_projs", "doctor", "sync_xcode_defaults", "manage_workflows", "debug_detach")
private val buildPrefixes = listOf("get_", "session_", "scaffold_", "swift_package_", "xcode_")
private val buildSuffixes = listOf("_macos", "_mac_app")

/** Most tools of Xcode read and write files, so only these count. Xcode keeps the device, which can be this computer. */
private fun xcode(tool: String, input: JsonObject): DeviceUse? = when {
    tool in setOf("RunProject", "RunAllTests", "RunSomeTests", "InvokeDebuggerCommand") -> DeviceUse(kinds = setOf(IOS_SIM, IOS_REAL, DESKTOP))
    !tool.startsWith("DeviceInteraction") || tool in setOf("DeviceInteractionEndSession", "DeviceInteractionListRunningApplications") -> null
    else -> DeviceUse(input.names("deviceIdentifier", "deviceUUID"), setOf(IOS_SIM, IOS_REAL))
}

/** The other tools use the device of the session, so the call that starts it has to name one. */
private fun appium(tool: String, input: JsonObject): DeviceUse? {
    val action = input["action"].text()
    return when (tool) {
        "generate_locators", "appium_prepare_ios_real_device" -> null
        "select_device" -> input.names("deviceUdid").takeIf { it.isNotEmpty() }?.let { DeviceUse(it) }
        "prepare_ios_simulator" -> DeviceUse(input.names("udid"), setOf(IOS_SIM), "`udid`").orNames()
        "appium_session_management" -> when (action) {
            "create" -> DeviceUse(udidsIn(input["capabilities"].asObject()).toSet(), everyKind, "`appium:udid` in `capabilities`").orNames()
            "attach" -> DeviceUse(kinds = everyKind)
            else -> null
        }
        else -> DeviceUse(kinds = everyKind)
    }
}

private fun udidsIn(input: JsonElement): List<String> = when (input) {
    is JsonObject -> input.names("appium:udid", "udid").toList() + input.values.flatMap(::udidsIn)
    is JsonArray -> input.flatMap(::udidsIn)
    else -> emptyList()
}

private fun maestro(tool: String, input: JsonObject): DeviceUse? {
    if (tool in setOf("list_devices", "cheat_sheet", "query_docs", "check_flow_syntax", "open_maestro_viewer") || "cloud" in tool) return null
    return DeviceUse(input.names("device_id"), everyKind - DESKTOP, "`device_id`").orNames()
}

private val simulatorTools = setOf("ui_tap", "ui_type", "ui_swipe", "ui_view", "ui_describe_all", "ui_describe_point", "ui_find_element")

/** `stop_recording` ends the recordings of every simulator. */
private fun iosSimulator(tool: String, input: JsonObject): DeviceUse? = when (tool) {
    "get_booted_sim_id" -> null
    "open_simulator", "stop_recording" -> DeviceUse(kinds = setOf(IOS_SIM))
    else -> DeviceUse(input.names("udid"), setOf(IOS_SIM), "`udid`").orNames()
}

/** The other tools of this server name an app, which can also run in a browser or on this computer. */
private fun flutterLaunch(input: JsonObject): DeviceUse? {
    val devices = input.names("device") - setOf("chrome", "edge", "web-server", "macos", "linux", "windows")
    return devices.takeIf { it.isNotEmpty() }?.let { DeviceUse(it) }
}

private val everyKind = DeviceKind.entries.toSet()

/** A device that has a name in the call needs its own lease, and one of the same kind is not enough. */
private fun DeviceUse.orNames() = if (names.isEmpty()) this else DeviceUse(names)

private fun JsonObject.names(vararg keys: String) = keys.mapNotNull { this[it].text()?.ifEmpty { null } }.toSet()

/** Some clients send an object as text. */
private fun JsonElement?.asObject(): JsonObject =
    this as? JsonObject ?: text()?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: JsonObject(emptyMap())
