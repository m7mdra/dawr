package dawr.core

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RareDeviceToolsTest {
    /** Runs [test] on every command, and names all that fail. */
    private fun check(vararg commands: String, test: (command: String) -> Unit) =
        assertEquals(emptyList(), commands.filter { runCatching { test(it) }.isFailure })

    @Test
    fun `a command that uses a device needs a lease`() = check(
        "tuist run App",
        "tuist run App@1.2.0 --device 'iPhone 17'",
        "tuist test",
        "tuist test App --device 'iPhone 17'",
        "tuist test App -- -destination 'platform=iOS,id=X'",
        "tuist xcodebuild test -scheme App -destination 'id=X'",
        "tuist xcodebuild -scheme App -destination 'id=X' test",
        "bazel mobile-install //app",
        "bazel --output_base /tmp/out mobile-install --start_app //app",
        "npx @bazel/bazelisk mobile-install //app",
        "bazelisk --bazelrc=ci.rc mobile-install //app",
        "buck2 install //app",
        "buck2 --isolation-dir x install -r //app",
        "shorebird preview",
        "shorebird preview --platform android --app-id X",
        "marathon",
        "marathon -m Marathonfile",
        "marathon run",
        "ndk-gdb",
        "ndk-gdb --launch",
        "\$ANDROID_NDK_HOME/ndk-gdb -p app",
        "python3 ndk-gdb.py",
        "./record_android_trace -o trace.perfetto-trace -t 10s sched",
        "python3 tools/record_android_trace -t 10s sched",
        "python3 -u record_android_trace -t 10s sched",
        "python3.12 record_android_trace -t 10s sched",
        "heap_profile -n com.example.app",
        "python3 heap_profile android -n com.example.app",
        "java_heap_dump -n com.example.app",
        "cpu_profile -n com.example.app",
        "python3 app_profiler.py -p com.example.app",
        "python app_profiler.py -p com.example.app",
        "cd simpleperf && ./app_profiler.py -p com.example.app",
        "python3 run_simpleperf_on_device.py list",
        "python3 api_profiler.py collect -p com.example.app",
        "applesimutils --byId X --setPermissions location=always",
        "applesimutils --booted --biometricMatch",
        "gmtool --format json admin stop X",
        "gmtool admin factoryreset X",
        "gmtool device install a.apk",
        "gmsaas instances stop X",
        "gmsaas --format json instances adbdisconnect",
        "axe tap -x 1 -y 2 --udid X",
        "axe describe-ui --udid X",
        "axe --output json screenshot --udid X",
        "axe remote mirror --device X",
        "cfgutil install-app a.ipa",
        "cfgutil --ecid 0x1 erase",
        "cfgutil -f restore",
        "iproxy 8100:8100",
        "iproxy -u X 8100:8100",
        "heimdall flash --BOOT boot.img",
        "heimdall print-pit",
        "gnirehtet run",
        "java -jar gnirehtet.jar start X",
        "xcodebuildmcp simulator build-and-run --scheme App",
        "npx -y xcodebuildmcp@latest simulator test --scheme App",
        "npx mobilebuildmcp@latest ui-automation tap --element-ref e1",
        "mobilebuildmcp --log-level error device install --device-id X",
        "mobilebuildmcp simulator-management erase",
        "mobilebuildmcp debugging attach",
        "mobilebuildmcp xcode-ide call-tool --remote-tool RunProject",
        "./ci.sh tuist test",
        "bash -c 'marathon -m Marathonfile'",
    ) { command -> assertNotNull(denial(command)) }

    @Test
    fun `builds, lists and other tools with the same name pass`() = check(
        "tuist generate",
        "tuist build App",
        "tuist install",
        "tuist test --help",
        "tuist test App --build-only",
        "tuist test App --platform macos",
        "tuist test list",
        "tuist test case show X",
        "tuist xcodebuild build -scheme App",
        "bazel build //app",
        "bazel test //lib:tests",
        "bazel help mobile-install",
        "bazel query 'deps(//app)'",
        "buck2 build //app",
        "buck2 test //lib:tests",
        "shorebird release android",
        "shorebird patch ios",
        "shorebird doctor",
        "shorebird preview --help",
        "shorebird preview --platform macos",
        "marathon version",
        "marathon parse -m Marathonfile",
        "marathon --help",
        "marathon --master zk://a:2181/mesos --zk zk://a:2181/marathon",
        "./deploy.sh marathon",
        "ndk-gdb --help",
        "ndk-gdb --launch-list",
        "ndk-build",
        "record_android_trace --help",
        "heap_profile host -- ./tool",
        "python3 report.py -i perf.data",
        "python3 -m http.server",
        "python3 -c 'import app_profiler' app_profiler.py",
        "applesimutils",
        "applesimutils --list",
        "gmtool version",
        "gmtool admin list",
        "gmtool admin start X",
        "gmtool admin edit X --density 420",
        "gmtool admin create 'Pixel 7' x y",
        "gmsaas instances list",
        "gmsaas instances start X test",
        "gmsaas adb start",
        "axe https://example.com --tags wcag2a",
        "npx axe https://example.com --save out.json",
        "npx @axe-core/cli https://example.com",
        "axe list-simulators",
        "axe init",
        "./test.sh axe",
        "cfgutil list",
        "cfgutil --format JSON list",
        "iproxy",
        "iproxy --help",
        "iproxy -v",
        "heimdall detect",
        "heimdall print-pit --file a.pit",
        "gnirehtet relay",
        "java -jar gnirehtet.jar relay",
        "npx -y xcodebuildmcp@latest mcp",
        "xcodebuildmcp simulator list",
        "xcodebuildmcp simulator build --scheme App",
        "xcodebuildmcp simulator get-app-path --scheme App",
        "xcodebuildmcp simulator test --help",
        "xcodebuildmcp macos build-and-run --scheme App",
        "mobilebuildmcp swift-package test",
        "mobilebuildmcp tools",
        "idevice_id -l",
        "idevice_id",
    ) { command -> assertNull(denial(command)) }

    @Test
    fun `the other tools for an iPhone still need a lease`() = check("ideviceinstaller -l", "ideviceinfo", "idevicesyslog") { assertNotNull(denial(it)) }

    private val phone = Device("android:P", DeviceKind.ANDROID_REAL, "P", "Phone", null, DeviceState.ONLINE)
    private val simulator = Device("ios:S", DeviceKind.IOS_SIM, "S", "iPhone", null, DeviceState.ONLINE)

    private fun other(command: String, mine: Device, vararg known: Device) = otherDeviceIn(listOf("sh", "-c", command), mine, listOf(mine, *known))

    @Test
    fun `nobody may stop the devices of every agent`() = check("gmsaas adb stop", "gmsaas --format json adb stop", "gmtool admin stopall") { command ->
        assertContains(assertNotNull(denial(command)), "cuts off every other agent")
        assertContains(assertNotNull(other(command, phone)), "cuts off every other agent")
    }

    @Test
    fun `applesimutils has to name the leased simulator, because it takes all of them`() {
        check(
            "applesimutils --clearKeychain",
            "applesimutils --booted --clearKeychain",
            "applesimutils --byName iPhone --clearKeychain",
        ) { command -> assertContains(assertNotNull(other(command, simulator)), "Name the leased one with `--byId \"{device}\"`.") }
        check(
            "applesimutils --byId S --clearKeychain",
            "applesimutils --byUDID s --clearKeychain",
            "applesimutils --clearKeychain --byId \"\$SIMULATOR\"",
            "applesimutils --list",
        ) { command -> assertNull(other(command, simulator)) }
    }

    @Test
    fun `marathon runs only when no other Android device is connected`() {
        val offline = Device("android:O", DeviceKind.ANDROID_REAL, "O", "Old phone", null, DeviceState.OFFLINE)
        val emulator = Device("android:avd:A", DeviceKind.ANDROID_EMU, "emulator-5554", "A", null, DeviceState.ONLINE)
        assertNull(other("marathon -m Marathonfile", phone, simulator, offline))
        assertNull(other("marathon version", phone, emulator))
        assertEquals(
            "`marathon -m Marathonfile` uses every connected device, also android:avd:A, which this lease does not cover. Run the tests with another tool.",
            other("marathon -m Marathonfile", phone, simulator, offline, emulator),
        )
    }
}
