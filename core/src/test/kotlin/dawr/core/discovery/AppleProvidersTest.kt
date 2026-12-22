package dawr.core.discovery

import dawr.core.Device
import dawr.core.DeviceKind.IOS_REAL
import dawr.core.DeviceKind.IOS_SIM
import dawr.core.DeviceState.OFFLINE
import dawr.core.DeviceState.ONLINE
import dawr.core.DeviceState.SHUTDOWN
import dawr.core.DeviceState.UNAUTHORIZED
import dawr.core.Discovery
import dawr.core.FoundDevice
import java.nio.file.Files
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppleProvidersTest {
    private val xcrun = Path("/usr/bin/xcrun")
    private val simulator = "AAAAAAAA-0000-4000-8000-00000000000"
    private val listSimulators = "xcrun simctl list devices -j"
    private val listDevices = "xcrun devicectl list devices --json-output FILE"

    private fun devicectl(json: String) = DevicectlProvider(xcrun, tools(listDevices to json)).discover()

    @Test
    fun `simctl gives the usable iOS simulators, running or not`() {
        val found = SimctlProvider(xcrun, tools(listSimulators to fixture("simctl.json"))).discover()

        assertEquals(
            Discovery(
                listOf(
                    FoundDevice("ios:${simulator}1", IOS_SIM, "${simulator}1", "iPhone 17 Pro", "iOS 27.3", 27, ONLINE),
                    FoundDevice("ios:${simulator}2", IOS_SIM, "${simulator}2", "iPad Air", "iOS 27.3", 27, SHUTDOWN),
                    FoundDevice("ios:${simulator}3", IOS_SIM, "${simulator}3", "iPhone 16", "iOS 26.4.1", 26, OFFLINE),
                ),
            ),
            found,
        )
    }

    @Test
    fun `tells whether a simulator or an iPhone is online now`() {
        val simctl = SimctlProvider(xcrun, tools(listSimulators to fixture("simctl.json")))
        val devicectl = DevicectlProvider(xcrun, tools(listDevices to fixture("devicectl.json")))
        fun simulator(id: String) = simctl.isAtItsAddress(Device("ios:$id", IOS_SIM, id, "x", null, ONLINE))
        fun iPhone(id: String) = devicectl.isAtItsAddress(Device("ios:$id", IOS_REAL, id, "x", null, ONLINE))

        assertEquals(listOf(true, false, false, false), listOf("1", "2", "3", "9").map { simulator(simulator + it) })
        assertEquals(listOf(true, false, false), listOf("1A", "3C", "4D").map { iPhone("00000000-00000000000000$it") })
    }

    @Test
    fun `devicectl gives iPhones and iPads by hardware UDID and skips simulators and watches`() {
        assertEquals(
            Discovery(
                listOf(
                    FoundDevice("ios:00000000-000000000000001A", IOS_REAL, "00000000-000000000000001A", "Test iPhone", "iOS 27.2", 27, ONLINE),
                    FoundDevice("ios:00000000-000000000000002B", IOS_REAL, "00000000-000000000000002B", "Idle iPad", "iOS 26.5", 26, ONLINE),
                    FoundDevice("ios:00000000-000000000000003C", IOS_REAL, "00000000-000000000000003C", "Unplugged iPhone", "iOS 26.0", 26, OFFLINE),
                    FoundDevice("ios:00000000-000000000000004D", IOS_REAL, "00000000-000000000000004D", "New iPhone", "iOS 27.0", 27, UNAUTHORIZED),
                ),
            ),
            devicectl(fixture("devicectl.json")),
        )
    }

    @Test
    fun `devicectl works with only the old fields and with only the new ones`() {
        assertEquals(listOf("Test iPhone" to "iOS 17.4"), devicectl(fixture("devicectl-old-fields.json")).devices.map { it.name to it.os })
        assertEquals(listOf("Test iPhone" to "iOS 28.0"), devicectl(fixture("devicectl-new-fields.json")).devices.map { it.name to it.os })
    }

    @Test
    fun `output that is not JSON is a tool failure with a short message`() {
        val messages = listOf<() -> Unit>(
            { SimctlProvider(xcrun, tools(listSimulators to "oops {")).discover() },
            { devicectl("") },
            { devicectl("""{"result": []}""") },
        ).map { assertFailsWith<ToolFailedException> { it() }.message }

        assertEquals(setOf<String?>("cannot read its JSON"), messages.toSet())
    }

    @Test
    fun `devicectl leaves no file behind`() {
        val runner = tools(listDevices to fixture("devicectl.json"))
        DevicectlProvider(xcrun, runner).discover()

        assertFalse(Files.exists(Path(runner.calls.single().substringAfterLast(" "))))
    }

    @Test
    fun `a Mac without Xcode, or no Mac, has no Apple source`() {
        assertTrue(SimctlProvider(xcrun, tools("xcrun --find simctl" to "/x")).isAvailable())
        assertTrue(DevicectlProvider(xcrun, tools("xcrun --find devicectl" to "/x")).isAvailable())
        val withoutXcode = CommandRunner { throw ToolFailedException("exit code 72", exitCode = 72) }
        assertFalse(SimctlProvider(xcrun, withoutXcode).isAvailable())
        assertFalse(DevicectlProvider(xcrun, withoutXcode).isAvailable())
        assertFalse(SimctlProvider(null, tools()).isAvailable())
        assertFalse(DevicectlProvider(null, tools()).isAvailable())
    }

    @Test
    fun `an xcrun that hangs is a failure, not a missing Xcode`() {
        val hanging = CommandRunner { throw ToolFailedException("no answer in 20 seconds") }

        assertFailsWith<ToolFailedException> { SimctlProvider(xcrun, hanging).isAvailable() }
        assertFailsWith<ToolFailedException> { DevicectlProvider(xcrun, hanging).isAvailable() }
    }

    private fun iPhone(connection: String, visibility: String = "default") = devicectl(
        """{"result":{"devices":[{"visibilityClass":"$visibility","connectionProperties":{$connection},"hardwareProperties":{"udid":"U1","platform":"iOS"}}]}}""",
    ).devices.map { it.state }

    @Test
    fun `an iPhone is offline when its tunnel is unavailable or it has no transport`() {
        assertEquals(listOf(ONLINE), iPhone(""""pairingState":"paired","tunnelState":"disconnected","transportType":"wired""""))
        assertEquals(listOf(OFFLINE), iPhone(""""pairingState":"paired","tunnelState":"unavailable","transportType":"wired""""))
        assertEquals(listOf(OFFLINE), iPhone(""""pairingState":"paired","tunnelState":"disconnected""""))
    }

    @Test
    fun `a simulator is skipped by its visibility class alone`() {
        assertEquals(emptyList(), iPhone(""""pairingState":"paired","tunnelState":"connected","transportType":"sameMachine"""", visibility = "simulators"))
    }

    @Test
    fun `a simulator boots, and is ready when simctl says so`() {
        val simulator = Device("ios:UDID-1", IOS_SIM, "UDID-1", "iPhone 17", "iOS 27", SHUTDOWN)
        val tools = tools("xcrun simctl boot UDID-1" to "", "xcrun simctl bootstatus UDID-1" to "Finished\n")

        assertEquals(null, SimctlProvider(xcrun, tools).boot(simulator, Path("unused")))
        assertEquals(true, SimctlProvider(xcrun, tools).isReady(simulator))
        assertEquals(false, SimctlProvider(xcrun, tools()).isReady(simulator))
    }
}
