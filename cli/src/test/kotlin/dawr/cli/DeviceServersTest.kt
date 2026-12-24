package dawr.cli

import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Clock
import java.time.Duration
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private const val SIM = "SIM-0001"
private const val OTHER_SIM = "SIM-0002"
private const val IPHONE = "IPHONE-0001"
private const val ANDROID = "PHONE0001"

class DeviceServersTest {
    @TempDir
    lateinit var temp: Path

    private val home get() = temp.resolve("home")

    private val source = object : DeviceProvider {
        override val name = "test"
        override val kinds = DeviceKind.entries.toSet() - DeviceKind.DESKTOP
        override fun isAvailable() = true
        override fun discover() = Discovery(
            listOf(
                FoundDevice("ios:$SIM", DeviceKind.IOS_SIM, SIM, "iPhone 17", "iOS 27.0", 27, DeviceState.ONLINE),
                FoundDevice("ios:$OTHER_SIM", DeviceKind.IOS_SIM, OTHER_SIM, "iPhone 17", "iOS 27.0", 27, DeviceState.ONLINE),
                FoundDevice("ios:$IPHONE", DeviceKind.IOS_REAL, IPHONE, "My iPhone", "iOS 27.0", 27, DeviceState.ONLINE),
                FoundDevice("android:$ANDROID", DeviceKind.ANDROID_REAL, ANDROID, "Phone", "Android 16", 36, DeviceState.ONLINE),
            ),
        )
        override fun isAtItsAddress(device: Device) = true
    }

    private fun dawr(vararg args: String): String {
        val (out, err) = StringBuilder() to StringBuilder()
        val cli = Cli(mapOf("DAWR_HOME" to "$home"), Clock.systemUTC(), { out.appendLine(it) }, { err.appendLine(it) }, listOf(source), Timing(pause = Duration.ofMillis(20)))
        assertEquals(0, cli.run(args.toList()), "$err")
        return "$out"
    }

    private class Run(val code: Int, val err: String)

    private fun call(tool: String, input: String = "{}"): Run {
        val err = StringBuilder()
        val json = """{"session_id":"s1","cwd":"/work/app","tool_name":"$tool","tool_input":$input}"""
        return Run(guard(json.byteInputStream(), { err.appendLine(it) }, {}, mapOf("DAWR_HOME" to "$home")), "$err")
    }

    /** Claims [device] and shows the guard that the lease is ours. */
    private fun lease(device: String): String {
        val lease = dawr("claim", "--device", device, "--owner", "me").lines().first().removePrefix("lease: ")
        assertEquals(0, call("Bash", """{"command":"dawr renew $lease"}""").code)
        return lease
    }

    private fun release(lease: String) = dawr("release", lease)

    private fun sql(query: String): List<String> = DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db ->
        db.createStatement().use { statement -> statement.executeQuery(query).use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } } }
    }

    private fun passes(vararg calls: Pair<String, String>) = calls.forEach { (tool, input) -> call(tool, input).let { assertEquals(0, it.code, "$tool $input: ${it.err}") } }

    private fun isBlocked(vararg calls: Pair<String, String>) = calls.forEach { (tool, input) -> assertEquals(2, call(tool, input).code, "$tool $input") }

    private val usesDevice = listOf(
        "mcp__XcodeBuildMCP__tap" to """{"elementRef":"e1"}""",
        "mcp__xcodebuildmcp__build_run_sim" to "{}",
        "mcp__MobileBuildMCP__test_sim" to """{"simulatorId":"$SIM"}""",
        "mcp__mobilebuildmcp__type_text" to """{"text":"a"}""",
        "mcp__XcodeBuildMCP__screenshot" to "{}",
        "mcp__XcodeBuildMCP__open_sim" to "{}",
        "mcp__XcodeBuildMCP__a_tool_of_tomorrow" to "{}",
        "mcp__XcodeBuildMCP__install_app_device" to """{"deviceId":"$IPHONE"}""",
        "mcp__XcodeBuildMCP__session_set_defaults" to """{"simulatorId":"$SIM"}""",
        "mcp__XcodeBuildMCP__sync_xcode_defaults" to "{}",
        "mcp__XCodeBuildMCP__tap" to "{}",
        "mcp__XcodeBuildMCP__xcode_ide_call_tool" to """{"remoteTool":"RunProject","arguments":{}}""",
        "mcp__plugin_xcode-tools_ios-simulator__ui_tap" to """{"udid":"$SIM"}""",
        "mcp__plugin_xcode-tools_ios-simulator__screenshot" to "{}",
        "mcp__plugin_xcode-tools_appium-mcp__appium_gesture" to """{"action":"tap"}""",
        "mcp__plugin_xcode-tools_maestro__run" to """{"device_id":"$SIM"}""",
        "mcp__plugin_maestro-kit_XcodeBuildMCP__tap" to "{}",
        "mcp__ios-simulator__ui_tap" to """{"udid":"$SIM","x":1,"y":2}""",
        "mcp__iOS_Simulator__install_app" to """{"udid":"$SIM"}""",
        "mcp__ios-simulator__stop_recording" to "{}",
        "mcp__sim__ui_type" to """{"text":"a"}""",
        "mcp__maestro__run" to """{"device_id":"$ANDROID","yaml":"- tapOn: A"}""",
        "mcp__maestro__inspect_screen" to """{"device_id":"$SIM"}""",
        "mcp__maestro__take_screenshot" to "{}",
        "mcp__appium-mcp__appium_gesture" to """{"action":"tap"}""",
        "mcp__tests__appium_app_lifecycle" to """{"action":"install"}""",
        "mcp__appium__prepare_ios_simulator" to """{"udid":"$SIM"}""",
        "mcp__appium__select_device" to """{"platform":"android","deviceUdid":"$ANDROID"}""",
        "mcp__appium__appium_session_management" to """{"action":"create","platform":"android"}""",
        "mcp__appium__appium_session_management" to """{"action":"attach","sessionId":"1"}""",
        "mcp__xcode__DeviceInteractionStartSession" to """{"deviceIdentifier":"$SIM"}""",
        "mcp__xcode-tools__DeviceInteractionSynthesize" to "{}",
        "mcp__apple__DeviceInteractionInstallAndRun" to "{}",
        "mcp__xcode__RunSomeTests" to "{}",
        "mcp__dart__launch_app" to """{"root":"/a","device":"$SIM"}""",
        "mcp__flutter__launch_app" to """{"root":"/a","device":"$ANDROID"}""",
    )

    private val usesNone = listOf(
        "mcp__XcodeBuildMCP__list_sims" to "{}",
        "mcp__XcodeBuildMCP__list_devices" to "{}",
        "mcp__XcodeBuildMCP__build_sim" to """{"simulatorName":"iPhone 17"}""",
        "mcp__XcodeBuildMCP__build_device" to "{}",
        "mcp__XcodeBuildMCP__get_sim_app_path" to """{"simulatorId":"$SIM"}""",
        "mcp__XcodeBuildMCP__session_set_defaults" to """{"scheme":"App"}""",
        "mcp__XcodeBuildMCP__session_show_defaults" to "{}",
        "mcp__XcodeBuildMCP__test_macos" to "{}",
        "mcp__XcodeBuildMCP__launch_mac_app" to "{}",
        "mcp__XcodeBuildMCP__swift_package_run" to "{}",
        "mcp__XcodeBuildMCP__debug_detach" to "{}",
        "mcp__XcodeBuildMCP__xcode_ide_list_tools" to "{}",
        "mcp__XcodeBuildMCP__xcode_ide_call_tool" to """{"remoteTool":"XcodeRead","arguments":{"path":"a"}}""",
        "mcp__ios-simulator__get_booted_sim_id" to "{}",
        "mcp__maestro__list_devices" to "{}",
        "mcp__maestro__cheat_sheet" to "{}",
        "mcp__maestro__run_on_cloud" to """{"device_model":"pixel_6"}""",
        "mcp__maestro__describe_cloud_run" to """{"device":"pixel_6"}""",
        "mcp__maestro__run" to """{"device_id":"chromium","yaml":"x"}""",
        "mcp__maestro__take_screenshot" to """{"device_id":"chromium"}""",
        "mcp__appium__appium_documentation_query" to """{"query":"a"}""",
        "mcp__appium__appium_skills" to "{}",
        "mcp__plugin_maestro-kit_XcodeBuildMCP__list_sims" to "{}",
        "mcp__plugin_appium-kit_xcode__XcodeRead" to "{}",
        "mcp__appium__select_device" to """{"platform":"ios"}""",
        "mcp__appium__generate_locators" to "{}",
        "mcp__appium__appium_prepare_ios_real_device" to """{"udid":"$IPHONE"}""",
        "mcp__appium__appium_session_management" to """{"action":"list"}""",
        "mcp__appium__appium_session_management" to """{"action":"delete"}""",
        "mcp__xcode__XcodeRead" to "{}",
        "mcp__xcode__BuildProject" to "{}",
        "mcp__xcode__XcodeListRunDestinations" to "{}",
        "mcp__xcode__DeviceInteractionEndSession" to "{}",
        "mcp__dart__launch_app" to """{"root":"/a","device":"chrome"}""",
        "mcp__dart__launch_app" to """{"root":"/a","device":"macos"}""",
        "mcp__dart__launch_app" to """{"root":"/a","device":"Chrome"}""",
        "mcp__dart__hot_reload" to "{}",
        "mcp__dart__run_tests" to "{}",
        "mcp__playwright__browser_click" to """{"device":"x"}""",
        "mcp__shop__launch_app" to """{"device":"x"}""",
        "mcp__components__ui_list" to "{}",
    )

    @Test
    fun `without a lease every tool that uses a device is blocked`() {
        isBlocked(*usesDevice.toTypedArray())
        assertFalse(home.exists())

        dawr("claim", "--device", SIM, "--owner", "somebody else")
        isBlocked(*usesDevice.toTypedArray())
    }

    @Test
    fun `lists, builds and tools of other servers pass`() {
        passes(*usesNone.toTypedArray())
        assertFalse(home.exists())
    }

    @Test
    fun `the settings call the guard for every tool that uses a device`() {
        val matcher = Regex(DEVICE_TOOLS)

        usesDevice.forEach { (tool, _) -> assertEquals(true, matcher.containsMatchIn(tool), tool) }
        listOf("mcp__mobile-mcp__mobile_list_apps", "mcp__plugin_x_mobile__mobile_click").forEach { assertEquals(true, matcher.containsMatchIn(it), it) }
        listOf("mcp__playwright__browser_click", "mcp__github__get_file", "mcp__vscode__open_file", "mcp__figma__get_screenshot").forEach { assertEquals(false, matcher.containsMatchIn(it), it) }
    }

    @Test
    fun `a tool that names a device needs the lease of that one`() {
        lease(SIM)

        fun calls(device: String) = arrayOf(
            "mcp__XcodeBuildMCP__test_sim" to """{"simulatorId":"$device"}""",
            "mcp__XcodeBuildMCP__session_set_defaults" to """{"simulatorId":"$device","scheme":"App"}""",
            "mcp__ios-simulator__ui_tap" to """{"udid":"$device"}""",
            "mcp__maestro__run" to """{"device_id":"$device"}""",
            "mcp__appium__prepare_ios_simulator" to """{"udid":"$device"}""",
            "mcp__appium__select_device" to """{"platform":"ios","deviceUdid":"$device"}""",
            "mcp__appium__appium_session_management" to """{"action":"create","platform":"ios","capabilities":{"appium:udid":"$device"}}""",
            "mcp__appium__appium_session_management" to """{"action":"create","platform":"ios","capabilities":"{\"alwaysMatch\":{\"appium:udid\":\"$device\"}}"}""",
            "mcp__xcode__DeviceInteractionStartSession" to """{"deviceIdentifier":"$device"}""",
            "mcp__XcodeBuildMCP__xcode_ide_call_tool" to """{"remoteTool":"DeviceInteractionStartSession","arguments":{"deviceIdentifier":"$device"}}""",
            "mcp__XcodeBuildMCP__xcode_ide_call_tool" to """{"remoteTool":"DeviceInteractionStartSession","arguments":"{\"deviceIdentifier\":\"$device\"}"}""",
            "mcp__dart__launch_app" to """{"root":"/a","device":"$device"}""",
        )
        passes(*calls(SIM))
        isBlocked(*calls(OTHER_SIM))
        assertContains(call("mcp__ios-simulator__ui_tap", """{"udid":"$OTHER_SIM"}""").err, "No lease for `ui_tap` on ios:$OTHER_SIM. Run `dawr claim --device ios:$OTHER_SIM ")
    }

    @Test
    fun `a tool that could name its device has to`() {
        val simulator = lease(SIM)

        fun answer(tool: String, input: String = "{}") = call(tool, input).also { assertEquals(2, it.code, tool) }.err.trim()
        assertEquals("`ui_tap` can use another device. Name the leased one with `udid`, which is $SIM.", answer("mcp__ios-simulator__ui_tap"))
        assertEquals("`run` can use another device. Name the leased one with `device_id`, which is $SIM.", answer("mcp__maestro__run"))
        assertEquals("`ui_tap` can use another device. Name the leased one with `udid`, which is $SIM.", answer("mcp__ios-simulator__ui_tap", """{"udid":"booted"}"""))
        listOf("test_sim", "session_set_defaults").forEach { tool ->
            listOf("""{"simulatorName":"iPhone 17"}""", """{"simulatorId":"$SIM","simulatorName":"iPhone 17"}""", """{"deviceId":"$IPHONE","simulatorName":"iPhone 17"}""").forEach { input ->
                assertEquals("`$tool` can use another device. Name the leased one with only `simulatorId`, which is $SIM.", answer("mcp__XcodeBuildMCP__$tool", input))
            }
        }
        assertEquals(
            "`appium_session_management` can use another device. Name the leased one with `appium:udid` in `capabilities`, which is $SIM.",
            answer("mcp__appium__appium_session_management", """{"action":"create","platform":"ios","capabilities":"not json"}"""),
        )
        lease(OTHER_SIM)
        assertEquals("`ui_tap` can use another device. Name the leased one with `udid`.", answer("mcp__ios-simulator__ui_tap"))

        release(simulator)
        assertEquals("`ui_tap` can use another device. Name the leased one with `udid`, which is $OTHER_SIM.", answer("mcp__ios-simulator__ui_tap"))
    }

    @Test
    fun `a tool that cannot name a device needs a lease of the right kind`() {
        val simulatorTools = arrayOf("mcp__XcodeBuildMCP__tap" to "{}", "mcp__ios-simulator__stop_recording" to "{}")
        val phoneTools = arrayOf("mcp__XcodeBuildMCP__launch_app_device" to "{}")
        val iosTools = arrayOf("mcp__xcode__RunProject" to "{}", "mcp__xcode__DeviceInteractionSynthesize" to "{}")
        val anyTools = arrayOf("mcp__appium__appium_gesture" to """{"action":"tap"}""")

        val android = lease(ANDROID)
        passes(*anyTools)
        isBlocked(*simulatorTools, *phoneTools, *iosTools)
        release(android)

        val phone = lease(IPHONE)
        passes(*anyTools, *phoneTools, *iosTools)
        isBlocked(*simulatorTools)
        release(phone)

        lease(SIM)
        passes(*anyTools, *simulatorTools, *iosTools)
        isBlocked(*phoneTools)
    }

    @Test
    fun `the answer says which device to claim`() {
        fun answer(tool: String) = call(tool).err.trim()
        val rest = "--owner \"YOUR NAME\" --purpose \"YOUR TASK\"`, then `dawr renew LEASE`, which shows the guard that the lease is yours. " +
            "If you have its lease already, the second command is enough. Do not work around this."

        assertEquals("No lease for `tap`. Run `dawr claim --platform ios --kind sim $rest", answer("mcp__XcodeBuildMCP__tap"))
        assertEquals("No lease for `stop_app_device`. Run `dawr claim --platform ios --kind real $rest", answer("mcp__XcodeBuildMCP__stop_app_device"))
        assertEquals("No lease for `RunProject`. Run `dawr claim --platform ios $rest", answer("mcp__xcode__RunProject"))
        assertEquals("No lease for `appium_gesture`. Run `dawr claim $rest", answer("mcp__appium__appium_gesture"))
    }

    @Test
    fun `Xcode has names of its own for real devices`() {
        val session = "mcp__xcode__DeviceInteractionStartSession" to """{"deviceIdentifier":"CORE-DEVICE-1"}"""
        lease(SIM)
        isBlocked(session)
        assertContains(call(session.first, session.second).err, "Run `dawr claim --platform ios --kind real ")

        lease(IPHONE)
        passes(session)
        isBlocked("mcp__xcode__DeviceInteractionStartSession" to """{"deviceIdentifier":"$SIM","deviceUUID":"$OTHER_SIM"}""")
    }

    @Test
    fun `a phone that the server lists under another id has to go by the one of Dawr`() {
        val install = "mcp__XcodeBuildMCP__install_app_device"
        lease(SIM)
        assertContains(call(install, """{"deviceId":"CORE-DEVICE-1"}""").err, "No lease for `install_app_device`. Run `dawr claim --platform ios --kind real ")

        lease(IPHONE)
        val answer = call(install, """{"deviceId":"CORE-DEVICE-1"}""")
        assertEquals(2, answer.code)
        assertEquals("`install_app_device` can use another device. Name the leased one with `deviceId`, which is $IPHONE.", answer.err.trim())
        passes(install to """{"deviceId":"$IPHONE"}""")
    }

    @Test
    fun `an Appium session on this computer needs the lease of the computer`() {
        fun session(platform: String, capabilities: String) =
            "mcp__appium__appium_session_management" to """{"action":"create","platform":"$platform","remoteServerUrl":"http://localhost:4723","capabilities":$capabilities}"""
        val mac = arrayOf(
            session("general", """"{\"platformName\":\"mac\",\"appium:automationName\":\"Mac2\"}""""),
            session("general", """{"alwaysMatch":{"platformName":"Windows"}}"""),
        )
        lease(SIM)
        isBlocked(*mac)
        assertContains(call(mac[0].first, mac[0].second).err, "Run `dawr claim --platform desktop --owner ")

        dawr("add", "my-mac", "--name", "This computer", "--kind", "desktop")
        lease("my-mac")
        passes(*mac)
        isBlocked(session("ios", """{"platformName":"mac"}"""), session("general", """{"platformName":"ios"}"""))
        assertContains(call("mcp__appium__appium_session_management", """{"action":"create","platform":"ios"}""").err, "`appium:udid` in `capabilities`, which is $SIM.")
    }

    @Test
    fun `an app on this computer needs the lease of the computer`() {
        dawr("add", "my-mac", "--name", "This computer", "--kind", "desktop")
        isBlocked("mcp__xcode__RunProject" to "{}")

        lease("my-mac")
        passes("mcp__xcode__RunProject" to "{}")
        isBlocked("mcp__xcode__DeviceInteractionSynthesize" to "{}")
    }

    @Test
    fun `a call without a name keeps the lease alive and goes into the event log once`() {
        lease(SIM)
        DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db -> db.createStatement().use { it.executeUpdate("UPDATE leases SET last_activity = last_activity - 600") } }
        val before = sql("SELECT last_activity FROM leases").single().toLong()

        repeat(2) { passes("mcp__XcodeBuildMCP__type_text" to """{"text":"hunter2"}""") }

        assertEquals(true, sql("SELECT last_activity FROM leases").single().toLong() >= before + 600)
        assertEquals(listOf("ios:$SIM type_text"), sql("SELECT device_id || ' ' || detail FROM events WHERE type = 'tool'"))
        assertEquals(emptyList(), sql("SELECT detail FROM events WHERE detail LIKE '%hunter2%'"))
    }

    @Test
    fun `input of another shape stops nothing`() {
        lease(SIM)
        listOf("""{"udid":5}""", """{"udid":null}""", """{"udid":["$OTHER_SIM"]}""", """{"udid":""}""").forEach { isBlocked("mcp__ios-simulator__ui_tap" to it) }
        listOf("""{"remoteTool":5}""", """{"arguments":"[1]"}""", "{}").forEach { passes("mcp__XcodeBuildMCP__xcode_ide_call_tool" to it) }
        passes("mcp__appium__appium_session_management" to """{"action":5}""", "mcp__" to "{}", "mcp__xcode" to "{}")
    }
}
