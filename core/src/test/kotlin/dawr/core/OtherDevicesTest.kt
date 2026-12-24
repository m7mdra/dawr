package dawr.core

import dawr.core.DeviceKind.ANDROID_EMU
import dawr.core.DeviceKind.ANDROID_REAL
import dawr.core.DeviceKind.DESKTOP
import dawr.core.DeviceKind.IOS_SIM
import dawr.core.DeviceState.OFFLINE
import dawr.core.DeviceState.ONLINE
import dawr.core.DeviceState.SHUTDOWN
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class OtherDevicesTest {
    private val udid = "AAAAAAAA-0000-4000-8000-000000000001"
    private val mine = Device("android:avd:Pixel_7", ANDROID_EMU, "emulator-5554", "Pixel_7", "Android 14", ONLINE)
    private val known = listOf(
        mine,
        Device("android:PHONE0001", ANDROID_REAL, "PHONE0001", "SM-G991B", "Android 14", ONLINE),
        Device("android:avd:test", ANDROID_EMU, "test", "test", null, SHUTDOWN),
        Device("android:avd:Old", ANDROID_EMU, "emulator-5554", "Old", null, OFFLINE),
        Device("ios:$udid", IOS_SIM, udid, "iPhone 17", "iOS 27", ONLINE),
        Device("manual:mac", DESKTOP, "mac", "mac", null, ONLINE),
    )

    private fun check(vararg command: String) = otherDeviceIn(command.toList(), mine, known)

    @Test
    fun `an argument that names another device is refused`() {
        assertEquals("PHONE0001 is android:PHONE0001, which this lease does not cover.", check("flutter", "test", "-d", "PHONE0001"))
        listOf(
            arrayOf("adb", "-s", "PHONE0001", "install", "app.apk"),
            arrayOf("sh", "-c", "cd app && adb -s PHONE0001 install app.apk"),
            arrayOf("tool", "--device=PHONE0001"),
            arrayOf("tool", "android:PHONE0001"),
            arrayOf("xcodebuild", "test", "-destination", "id=${udid.lowercase()}"),
            arrayOf("env", "ANDROID_SERIAL=PHONE0001", "./gradlew", "connectedCheck"),
            arrayOf("flutter", "test", "-dPHONE0001"),
            arrayOf("sh", "-c", "scrcpy -sPHONE0001"),
        ).forEach { assertNotNull(check(*it), it.joinToString(" ")) }
    }

    @Test
    fun `adb may not pick a device without naming it, or name an unknown one`() {
        listOf(
            arrayOf("adb", "-d", "install", "app.apk"),
            arrayOf("/opt/sdk/adb", "-e", "shell"),
            arrayOf("adb", "-t", "3", "shell"),
            arrayOf("adb", "-t3", "shell"),
            arrayOf("adb", "-P", "5037", "-d", "shell"),
            arrayOf("bash", "-c", "true; 'adb' -d install app.apk"),
            arrayOf("adb", "-s", "UNKNOWN", "shell"),
            arrayOf("adb", "-s0123", "shell"),
            arrayOf("adb", "--one-device", "UNKNOWN", "start-server"),
            arrayOf("sh", "-c", "adb \\\n  -d install app.apk"),
        ).forEach { assertNotNull(check(*it), it.joinToString(" ")) }
    }

    @Test
    fun `a phone on Wi-Fi can also be named by its hardware serial`() {
        val phone = Device("android:PHONE0002", ANDROID_REAL, "192.168.1.5:5555", "SM-G991B", "Android 14", ONLINE)

        listOf("192.168.1.5:5555", "PHONE0002").forEach { assertNull(otherDeviceIn(listOf("adb", "-s", it, "shell"), phone, known + phone)) }
        assertNotNull(otherDeviceIn(listOf("adb", "-s", "PHONE0001", "shell"), phone, known + phone))
    }

    @Test
    fun `a tool that takes any device has to name this one`() {
        listOf(
            arrayOf("npx", "react-native", "run-android"),
            arrayOf("npx", "expo", "run:android"),
            arrayOf("npx", "expo", "run:android", "--device"),
            arrayOf("npx", "expo", "run:android", "--device", "UNKNOWN"),
            arrayOf("sh", "-c", "cd app && npx expo run:android"),
            arrayOf("npm", "run", "android"),
            arrayOf("yarn", "android"),
            arrayOf("npm", "run", "android", "--device", "emulator-5554"),
            arrayOf("npm", "run", "android", "--device=emulator-5554"),
            arrayOf("npm", "exec", "expo", "run:android", "--device", "emulator-5554"),
            arrayOf("npx", "expo@latest", "run:android"),
            arrayOf("npm", "start", "--", "--android"),
            arrayOf("yarn", "workspace", "mobile", "react-native", "run-android"),
            arrayOf("tools/accept.sh", "npx", "react-native", "run-android"),
            arrayOf("yarn", "workspace", "mobile", "expo", "run:android", "--device", "UNKNOWN"),
            arrayOf("sh", "-c", "nohup ".repeat(1_000) + "ls"),
            arrayOf("npx", "expo", "start", "--android"),
        ).forEach { assertNotNull(check(*it), it.joinToString(" ")) }
        assertEquals(
            "`npm run android --device emulator-5554` can use another device. Name the leased one after `--` with `--device \"{device}\"`, or with `--udid \"{device}\"` for React Native on iOS.",
            check("npm", "run", "android", "--device", "emulator-5554"),
        )
        assertEquals(
            "`yarn android` can use another device. Name the leased one with `--device \"{device}\"`, or with `--udid \"{device}\"` for React Native on iOS.",
            check("yarn", "android"),
        )

        listOf(
            arrayOf("npx", "react-native", "run-android", "--device", "emulator-5554"),
            arrayOf("npx", "expo", "run:android", "--device=emulator-5554"),
            arrayOf("npx", "expo", "run:android", "-d", "emulator-5554"),
            arrayOf("npm", "run", "android", "--", "--device", "emulator-5554"),
            arrayOf("sh", "-c", "npx expo run:android --device \"\$ANDROID_SERIAL\""),
            arrayOf("npm", "exec", "--", "expo", "run:android", "--device", "emulator-5554"),
            arrayOf("npm", "exec", "expo", "--", "run:android", "--device", "emulator-5554"),
            arrayOf("npx", "expo@latest", "run:android", "--device", "emulator-5554"),
            arrayOf("yarn", "android", "--device", "emulator-5554"),
            arrayOf("yarn", "workspace", "mobile", "react-native", "run-android", "--device", "emulator-5554"),
            arrayOf("npx", "expo", "start"),
            arrayOf("npm", "run", "build"),
            arrayOf("xcrun", "simctl", "list", "devices", "booted"),
            arrayOf("xcrun", "simctl", "list", "booted"),
            arrayOf("echo", "booted"),
        ).forEach { assertNull(check(*it), it.joinToString(" ")) }
    }

    @Test
    fun `Flutter has to name the leased device`() {
        val simulator = known.first { it.kind == IOS_SIM }
        val commands = listOf("run", "drive --target=a.dart", "attach", "install", "logs", "screenshot", "test integration_test", "run --release")

        for (command in commands.map { "flutter $it" }) {
            refusals(mine, command, "$command -d all", "$command -d UNKNOWN", "$command -d emulator", "$command -d emulator-5554 -d all", "$command -d", "fvm $command")
                .forEach { (text, answer) -> assertNotNull(answer, text) }
            refusals(mine, "$command -d emulator-5554", "$command -demulator-5554", "$command --device-id emulator-5554", "$command --device-id=EMULATOR-5554", "$command -d \"\$ANDROID_SERIAL\"", "$command -h")
                .forEach { (text, answer) -> assertNull(answer, text) }
            assertNull(refusals(simulator, "$command -d $udid").values.single(), command)
            assertNotNull(refusals(simulator, "$command -d UNKNOWN").values.single(), command)
        }
        assertEquals("`flutter run` can use another device. Name the leased one with `-d \"{device}\"`.", check("flutter", "run"))
        assertNull(check("flutter", "-d", "emulator-5554", "run"))
        assertNotNull(check("flutter", "-d", "all", "run"))
    }

    @Test
    fun `Flutter runs without a phone with every lease`() {
        val computer = known.first { it.kind == DESKTOP }
        val commands = arrayOf(
            "flutter run -d chrome", "flutter run -d Chrome", "flutter run -d web-server", "flutter run -d macos", "flutter run -d macOS", "flutter run -d linux", "flutter run -d windows",
            "flutter test", "flutter test test/a_test.dart", "flutter build apk", "flutter build ios", "flutter devices", "flutter pub get", "flutter emulators --launch Pixel_7", "flutter",
        )

        listOf(mine, computer).forEach { device -> refusals(device, *commands).forEach { (command, answer) -> assertNull(answer, "$command, ${device.id}") } }
        assertNotNull(check("flutter", "run", "-d", "chrome", "-d", "all"))
        refusals(computer, "flutter run -d mac", "maestro --device mac test a.yaml").forEach { (command, answer) -> assertNotNull(answer, command) }
        assertEquals("`flutter run` can use another device. Name the computer, for example with `-d macos`.", refusals(computer, "flutter run").values.single())
    }

    @Test
    fun `Patrol has to name the leased device`() {
        val simulator = known.first { it.kind == IOS_SIM }
        val computer = known.first { it.kind == DESKTOP }

        for (command in listOf("test", "test -t integration_test/a_test.dart", "develop", "drive", "test-without-building --release").map { "patrol $it" }) {
            refusals(
                mine, command, "$command -d all", "$command -d UNKNOWN", "$command -d emulator-5554,UNKNOWN", "$command -d emulator-5554 -d UNKNOWN", "$command -d emulator-5554 --devices all",
                "$command -d chrome,all", "$command -d", "$command -d ''", "fvm $command",
            ).forEach { (text, answer) -> assertNotNull(answer, text) }
            refusals(
                mine, "$command -d emulator-5554", "$command -demulator-5554", "$command --device=emulator-5554", "$command --devices emulator-5554", "$command -d \"\$ANDROID_SERIAL\"",
                "$command -d chrome", "$command -d Chrome", "$command -d macos", "$command --help",
            ).forEach { (text, answer) -> assertNull(answer, text) }
            assertNull(refusals(simulator, "$command -d $udid").values.single(), command)
            refusals(computer, command, "$command -d mac").forEach { (text, answer) -> assertNotNull(answer, text) }
            assertNull(refusals(computer, "$command -d macos").values.single(), command)
        }
        assertNotNull(check("patrol", "--flutter-command", "fvm flutter", "test"))
        listOf("doctor", "devices", "build android", "coverage pull", "update", "").forEach { assertNull(refusals(mine, "patrol $it").values.single(), it) }

        assertEquals("`patrol test` can use another device. Name the leased one with `-d \"{device}\"`.", check("patrol", "test"))
        assertEquals("`patrol test` can use another device. Name the computer, for example with `-d macos`.", refusals(computer, "patrol test").values.single())
    }

    @Test
    fun `Maestro has to name the leased device`() {
        for (command in listOf("test a.yaml", "test --shard-all 2 flows", "record a.yaml", "hierarchy", "query text=a", "studio")) {
            refusals(
                mine, "maestro $command", "maestro --device UNKNOWN $command", "maestro --device emulator-5554,UNKNOWN $command", "maestro -p android $command", "maestro --device= $command",
                "maestro -p web --device UNKNOWN $command", "maestro --device emulator-5554 --udid UNKNOWN $command",
            ).forEach { (text, answer) -> assertNotNull(answer, text) }
            refusals(
                mine, "maestro --device emulator-5554 $command", "maestro --udid=emulator-5554 $command", "maestro -p android --device \"\$ANDROID_SERIAL\" $command", "maestro --platform web $command",
                "maestro --device chromium $command", "maestro $command --help",
            ).forEach { (text, answer) -> assertNull(answer, text) }
        }
        assertNull(check("maestro", "test", "--device", "emulator-5554", "a.yaml"))
        assertNull(check("maestro", "test", "-p", "web", "a.yaml"))
        listOf("--version", "login", "cloud a.apk flows", "list-devices", "check-syntax a.yaml", "mcp", "start-device --platform android")
            .forEach { assertNull(refusals(mine, "maestro $it").values.single(), it) }

        assertEquals("`maestro test a.yaml` can use another device. Name the leased one with `--device \"{device}\"` right after `maestro`. For a flow in the browser, use `maestro -p web`.", check("maestro", "test", "a.yaml"))
        assertEquals(
            "`maestro test a.yaml` can use a phone or a simulator, and this lease covers none. For a flow in the browser, use `maestro -p web`.",
            refusals(known.first { it.kind == DESKTOP }, "maestro test a.yaml").values.single(),
        )
    }

    @Test
    fun `a build for the computer has to say so`() {
        val computer = known.first { it.kind == DESKTOP }

        assertEquals(
            "`xcodebuild test -destination 'name=My Mac'` can use a phone or a simulator, and this lease covers none. For the computer, use `-destination 'platform=macOS'`.",
            refusals(computer, "xcodebuild test -destination 'name=My Mac'").values.single(),
        )
        refusals(computer, "xcodebuild build -destination platform=macOS", "xcodebuild build -destination generic/platform=iOS -destination platform=macOS")
            .forEach { (command, answer) -> assertNull(answer, command) }
        assertNotNull(refusals(computer, "xcodebuild test -destination 'platform=iOS Simulator' -destination platform=macOS").values.single())
    }

    @Test
    fun `simctl has to name the leased simulator`() {
        val simulator = known.first { it.kind == IOS_SIM }
        refusals(
            simulator, "xcrun simctl install booted x.app", "xcrun simctl launch --console booted com.example", "xcrun simctl shutdown all", "xcrun simctl erase all",
            "xcrun simctl --set folder --profiles folder boot booted",
        ).forEach { (command, answer) -> assertEquals("Name the leased one with \"{device}\".", answer?.substringAfter(". "), command) }
        refusals(simulator, "xcrun simctl list devices booted", "xcrun simctl list booted", "xcrun simctl privacy X grant all com.example")
            .forEach { (command, answer) -> assertNull(answer, command) }
    }

    @Test
    fun `an iOS app is started on the leased simulator`() {
        val simulator = known.first { it.kind == IOS_SIM }

        listOf(arrayOf("react-native", "run-ios", "--udid", udid), arrayOf("expo", "run:ios", "--device", udid.lowercase()))
            .forEach { assertNull(otherDeviceIn(it.toList(), simulator, known), it.joinToString(" ")) }
        assertNotNull(otherDeviceIn(listOf("react-native", "run-ios"), simulator, known))
    }

    @Test
    fun `another simulator is refused by its name as well`() {
        val simulator = known.first { it.kind == IOS_SIM }
        val other = simulator.copy(id = "ios:B1", nativeId = "B1", name = "iPhone 16")
        fun boot(target: String) = otherDeviceIn(listOf("xcrun", "simctl", "boot", target), simulator, known + other)

        assertEquals("`iPhone 16` is another simulator. Name the leased one with \"{device}\".", boot("iPhone 16"))
        assertNull(boot(udid))
        assertNull(boot(simulator.name))
        val twin = simulator.copy(id = "ios:B2", nativeId = "B2")
        assertNotNull(otherDeviceIn(listOf("xcrun", "simctl", "boot", simulator.name), simulator, known + twin))
    }

    @Test
    fun `the Android CLI may not name another AVD`() {
        assertEquals("test is android:avd:test, which this lease does not cover.", check("android", "emulator", "stop", "test"))
        listOf(
            arrayOf("android", "emulator", "stop", "Old"),
            arrayOf("android", "emulator", "start", "--cold", "test"),
            arrayOf("android", "emulator", "remove", "--force", "test"),
            arrayOf("android", "--sdk", "/sdk", "emulator", "stop", "test"),
            arrayOf("android", "device", "hub", "--device=test"),
            arrayOf("android", "device", "hub", "--device", "TEST"),
            arrayOf("android", "profiler", "session", "terminate", "--device=test"),
            arrayOf("sh", "-c", "cd app && android emulator stop test"),
        ).forEach { assertNotNull(check(*it), it.joinToString(" ")) }

        listOf(
            arrayOf("android"),
            arrayOf("android", "emulator"),
            arrayOf("android", "emulator", "list"),
            arrayOf("android", "emulator", "stop", "Pixel_7"),
            arrayOf("android", "emulator", "stop", "emulator-5554"),
            arrayOf("android", "emulator", "create", "test"),
            arrayOf("android", "device", "hub", "--device=Pixel_7"),
            arrayOf("android", "device", "hub", "--device=emulator-5554"),
            arrayOf("android", "input", "--device=emulator-5554", "text", "test", "id=test"),
            arrayOf("android", "docs", "search", "test"),
        ).forEach { assertNull(check(*it), it.joinToString(" ")) }
    }

    @Test
    fun `the Android CLI has to name the leased device`() {
        val phone = known.first { it.kind == ANDROID_REAL }
        val commands = listOf(
            "run --apks=a.apk", "install a.apk", "layout", "screen capture", "device hub", "input tap id=a", "input text a id=a", "input key back",
            "input swipe id=a", "input scroll id=a", "profiler heapdump capture", "profiler systemtrace prepare", "profiler systemtrace start",
            "profiler systemtrace stop", "profiler leakcanary start", "profiler leakcanary dump", "profiler leakcanary events",
            "profiler leakcanary stop", "profiler session terminate",
        ).map { listOf("android") + it.split(' ') }
        fun refusal(command: List<String>, device: Device) = otherDeviceIn(command, device, known)

        for (command in commands) {
            assertNotNull(refusal(command, mine), "$command")
            assertNotNull(refusal(command, phone), "$command")
            assertNotNull(refusal(command + "--device=UNKNOWN", mine), "$command")
            assertNotNull(refusal(command + "--device=Pixel_7", phone), "$command")
            listOf("--device=emulator-5554", "--device=Pixel_7", "--device=\$ANDROID_SERIAL").forEach { assertNull(refusal(command + it, mine), "$command $it") }
            assertNull(refusal(command + "--device" + "PHONE0001", phone), "$command")
        }
        assertNotNull(check("android", "run", "a.apk", "--", "--device=emulator-5554"))

        listOf(listOf(), listOf("UNKNOWN"), listOf("Pixel_7")).forEach { assertNotNull(refusal(listOf("android", "emulator", "stop") + it, phone), "$it") }
        assertNotNull(check("android", "emulator", "stop"))
        assertNull(check("android", "emulator", "stop", "\$ANDROID_SERIAL"))

        listOf(
            "screen resolve --screenshot=a.png --string=#1", "profiler session list", "profiler session status", "emulator list", "emulator create medium_phone",
            "emulator start New", "emulator remove New", "run --help", "input tap -h", "sdk list", "docs search a", "device remote list",
        ).forEach { assertNull(refusal(listOf("android") + it.split(' '), phone), it) }

        assertEquals("`android layout` can use another device. Name the leased one with `--device=\"{device}\"`.", check("android", "layout"))
        assertEquals("`android input key back` can use another device. Name the leased one with `--device=\"{device}\"` right after `input`.", check("android", "input", "key", "back"))
        assertEquals("`android emulator stop` can use another device. Name the leased one with `\"{device}\"` after `stop`.", check("android", "emulator", "stop"))
    }

    @Test
    fun `an AVD with the name of the leased phone is still another device`() {
        val phone = Device("android:PHONE0003", ANDROID_REAL, "PHONE0003", "Pixel_7", null, ONLINE)

        assertNotNull(otherDeviceIn(listOf("android", "emulator", "stop", "Pixel_7"), phone, known + phone))
    }

    private fun refusals(mine: Device, vararg commands: String) = commands.associateWith { otherDeviceIn(listOf("sh", "-c", it), mine, known) }

    @Test
    fun `a tool of the other platform is refused`() {
        val simulator = known.first { it.kind == IOS_SIM }
        val computer = known.first { it.kind == DESKTOP }
        val android = arrayOf("adb install a.apk", "adb shell ls", "./gradlew connectedAndroidTest", "fastboot reboot", "scrcpy", "emulator -avd test", "mkdir x && adb logcat")
        val ios = arrayOf("xcrun simctl boot $udid", "xcrun devicectl device install app --device $udid a.app", "ideviceinstaller -i a.ipa", "xcodebuild test -scheme A -destination 'id=$udid'", "open -a Simulator")

        listOf(simulator, computer).forEach { device ->
            refusals(device, *android).forEach { (command, answer) -> assertEquals("works on Android devices, and this lease covers none.", answer?.substringAfterLast("` "), "$command, ${device.id}") }
        }
        listOf(mine, computer).forEach { device ->
            refusals(device, *ios).forEach { (command, answer) -> assertNotNull(answer, "$command, ${device.id}") }
        }
        assertEquals("`adb install a.apk` works on Android devices, and this lease covers none.", refusals(simulator, "cd app && adb install a.apk").values.single())
        assertEquals("`ideviceinfo` works on iOS devices, and this lease covers none.", refusals(mine, "ideviceinfo").values.single())
    }

    @Test
    fun `an app does not start on the other platform`() {
        val simulator = known.first { it.kind == IOS_SIM }
        assertEquals(
            "`npx expo run:android --device $udid` works on Android devices, and this lease covers none.",
            refusals(simulator, "npx expo run:android --device $udid").values.single(),
        )
        assertEquals("`npx react-native run-ios --udid emulator-5554` works on iOS devices, and this lease covers none.", refusals(mine, "npx react-native run-ios --udid emulator-5554").values.single())
    }

    @Test
    fun `lists, builds and tools of both platforms run with every lease`() {
        val computer = known.first { it.kind == DESKTOP }
        known.filter { it.state == ONLINE }.forEach { device ->
            refusals(device, "adb devices", "xcrun simctl list", "xcrun devicectl list devices", "./gradlew assembleDebug", "./gradlew installDist", "flutter test", "maestro list-devices", "npm test", "xcodebuild build -scheme A", "dawr exec 1-abcdefgh -- adb shell ls")
                .forEach { (command, answer) -> assertNull(answer, "$command, ${device.id}") }
        }
        refusals(computer, "xcodebuild test -scheme A -destination 'platform=macOS'", "xcodebuild test -scheme A -destination 'platform=macOS,variant=Mac Catalyst'")
            .forEach { (command, answer) -> assertNull(answer, command) }
        assertNotNull(refusals(computer, "xcodebuild test -scheme A -destination 'platform=macOS' -destination 'platform=iOS Simulator,name=iPhone 17'").values.single())
    }

    @Test
    fun `everything else passes`() {
        listOf(
            arrayOf("adb", "install", "-d", "-t", "app.apk"),
            arrayOf("adb", "-s", "emulator-5554", "shell", "ls", "-d", "/sdcard"),
            arrayOf("sh", "-c", "adb -s \"\$ANDROID_SERIAL\" shell"),
            arrayOf("./gradlew", "test"),
            arrayOf("flutter", "build", "mac"),
            arrayOf("tool", "XPHONE0001", "PHONE0001-log.txt", "log-dPHONE0001"),
            arrayOf("find", ".", "-name", "adb", "-type", "f"),
        ).forEach { assertNull(check(*it), it.joinToString(" ")) }
    }
}
