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
    "mcp__.*(__mobile_|[Xx][Cc]ode|[Mm]obile[Bb]uild|[Ii][Oo][Ss][-_][Ss]im|__ui_|[Mm]aestro|[Aa]ppium|__DeviceInteraction|__launch_app)"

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
        tool.startsWith("appium_") -> appium(tool, input)
        tool.startsWith("DeviceInteraction") -> xcode(tool, input)
        tool in simulatorTools -> iosSimulator(tool, input)
        // The name of a plugin comes first and can have such a word as well.
        else -> servers.filter { (word, _) -> word in server }.maxByOrNull { (word, _) -> server.lastIndexOf(word) }?.let { (_, use) -> use(tool, input) }
    }
}

/** `xcode` is also the start of `xcodebuild`, so it comes later. */
private val servers = listOf(
    "xcodebuild" to ::mobileBuild,
    "mobilebuild" to ::mobileBuild,
    "xcode" to ::xcode,
    "appium" to ::appium,
    "maestro" to ::maestro,
    "ios-sim" to ::iosSimulator,
    "dart" to ::flutter,
    "flutter" to ::flutter,
)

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
    val phone = input.names("deviceId")
    val names = input.names("simulatorId") + phone
    // Two simulators can have the same name, and the name wins over the id.
    val hasName = input.names("simulatorName").isNotEmpty()
    return when {
        tool == "xcode_ide_call_tool" -> xcode(input["remoteTool"].text().orEmpty(), input["arguments"].asObject())
        // The later calls use this device and do not name it.
        tool == "session_set_defaults" && names.isEmpty() && !hasName -> null
        tool != "session_set_defaults" && (tool in buildTools || buildPrefixes.any(tool::startsWith) || buildSuffixes.any(tool::endsWith)) -> null
        hasName -> DeviceUse(kinds = setOf(IOS_SIM), parameter = "only `simulatorId`")
        // The list of this server has another id for a real device than Dawr. The tools take both.
        phone.isNotEmpty() -> DeviceUse(names, setOf(IOS_REAL), "`deviceId`")
        names.isNotEmpty() -> DeviceUse(names, setOf(IOS_SIM), "`simulatorId`")
        else -> DeviceUse(kinds = setOf(if (tool.endsWith("_device")) IOS_REAL else IOS_SIM))
    }
}

private val buildTools = setOf("list_sims", "list_devices", "list_schemes", "build_sim", "build_device", "clean", "show_build_settings", "discover_projs", "doctor", "manage_workflows", "debug_detach")
private val buildPrefixes = listOf("get_", "session_", "scaffold_", "swift_package_", "xcode_")
private val buildSuffixes = listOf("_macos", "_mac_app")

/** Most tools of Xcode read and write files, so only these count. Xcode keeps the device, which can be this computer. */
private fun xcode(tool: String, input: JsonObject): DeviceUse? = when {
    tool in setOf("RunProject", "RunAllTests", "RunSomeTests", "InvokeDebuggerCommand") -> DeviceUse(kinds = setOf(IOS_SIM, IOS_REAL, DESKTOP))
    !tool.startsWith("DeviceInteraction") || tool in setOf("DeviceInteractionEndSession", "DeviceInteractionListRunningApplications") -> null
    else -> input.names("deviceIdentifier", "deviceUUID").let { names ->
        // Xcode has its own ids for real devices.
        DeviceUse(names, if (names.isEmpty()) setOf(IOS_SIM, IOS_REAL) else setOf(IOS_REAL))
    }
}

/** The other tools use the device of the session, so the call that starts it has to name one. */
private fun appium(tool: String, input: JsonObject): DeviceUse? {
    return when (tool) {
        "generate_locators", "appium_prepare_ios_real_device", "appium_documentation_query", "appium_skills" -> null
        "select_device" -> input.names("deviceUdid").takeIf { it.isNotEmpty() }?.let { DeviceUse(it, mobileKinds, "`deviceUdid`") }
        "prepare_ios_simulator" -> DeviceUse(input.names("udid"), setOf(IOS_SIM), "`udid`")
        "appium_session_management" -> when (input["action"].text()) {
            "create" -> appiumSession(input)
            "attach" -> DeviceUse(kinds = everyKind)
            else -> null
        }
        else -> DeviceUse(kinds = everyKind)
    }
}

private fun appiumSession(input: JsonObject): DeviceUse {
    val capabilities = input["capabilities"].asObject()
    val platform = valuesIn(capabilities, "platformName").map { it.lowercase() }
    val onComputer = input["platform"].text() !in setOf("android", "ios") && platform.isNotEmpty() && platform.all { it in setOf("mac", "windows", "linux") }
    return if (onComputer) DeviceUse(kinds = setOf(DESKTOP)) else DeviceUse(valuesIn(capabilities, "appium:udid", "udid").toSet(), mobileKinds, "`appium:udid` in `capabilities`")
}

private fun valuesIn(input: JsonElement, vararg keys: String): List<String> = when (input) {
    is JsonObject -> input.names(*keys).toList() + input.values.flatMap { valuesIn(it, *keys) }
    is JsonArray -> input.flatMap { valuesIn(it, *keys) }
    else -> emptyList()
}

private fun maestro(tool: String, input: JsonObject): DeviceUse? {
    // This id is a browser of its own.
    if (tool in maestroQueries || "cloud" in tool || input["device_id"].text() == "chromium") return null
    return DeviceUse(input.names("device_id"), mobileKinds, "`device_id`")
}

private val maestroQueries = setOf("list_devices", "cheat_sheet", "query_docs", "check_flow_syntax", "open_maestro_viewer")

private val simulatorTools = setOf("ui_tap", "ui_type", "ui_swipe", "ui_view", "ui_describe_all", "ui_describe_point", "ui_find_element")

/** `stop_recording` ends the recordings of every simulator. */
private fun iosSimulator(tool: String, input: JsonObject): DeviceUse? = when (tool) {
    "get_booted_sim_id" -> null
    "open_simulator", "stop_recording" -> DeviceUse(kinds = setOf(IOS_SIM))
    else -> DeviceUse(input.names("udid"), setOf(IOS_SIM), "`udid`")
}

/** The other tools of this server name an app, which can also run in a browser or on this computer. */
private fun flutter(tool: String, input: JsonObject): DeviceUse? {
    val device = input.names("device").singleOrNull()?.takeIf { it.lowercase() !in setOf("chrome", "edge", "web-server", "macos", "linux", "windows") }
    return if (tool == "launch_app" && device != null) DeviceUse(setOf(device)) else null
}

private val everyKind = DeviceKind.entries.toSet()
private val mobileKinds = everyKind - DESKTOP

private fun JsonObject.names(vararg keys: String) = keys.mapNotNull { this[it].text()?.ifEmpty { null } }.toSet()

/** Some clients send an object as text. */
private fun JsonElement?.asObject(): JsonObject =
    this as? JsonObject ?: text()?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: JsonObject(emptyMap())
