package dawr.core

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MoreDeviceToolsTest {
    /** Runs [test] on every command, and names all that fail. */
    private fun check(vararg commands: String, test: (command: String) -> Unit) =
        assertEquals(emptyList(), commands.filter { runCatching { test(it) }.isFailure })

    @Test
    fun `more tools need a lease`() = check(
        "fastboot reboot",
        "fastboot -s X flash boot b.img",
        "android run --apks=a.apk",
        "android --sdk=/sdk install a.apk",
        "android screen capture",
        "android layout",
        "android emulator start Pixel_7",
        "android emulator stop Pixel_7",
        "android input tap 'text=Submit'",
        "android input text 'user@example.com' 'id=email_input' --submit",
        "android input key back",
        "android input swipe 'id=list' --dir=up",
        "android input --device=X scroll 'id=list' --dir=down",
        "android --sdk /sdk input --device X tap 'text=Submit'",
        "android device hub",
        "android device hub --device=Pixel_7",
        "android profiler heapdump capture --process=com.a --output=a.hprof",
        "android profiler systemtrace start --package=com.a",
        "android profiler systemtrace stop",
        "android profiler leakcanary dump",
        "android profiler session terminate",
        "android profiler session terminate --device=Pixel_7 --session=1",
        "avdmanager delete avd -n Pixel_7",
        "bundletool install-apks --apks=a.apks",
        "bundletool build-apks --connected-device --bundle=a.aab",
        "java -jar /opt/bundletool-all-1.18.jar install-apks --apks=a.apks",
        "xcrun xctrace record --template 'Time Profiler' --device X --launch -- a",
        "ios install --path=a.ipa",
        "ios --udid X erase",
        "go-ios launch com.a",
        "pymobiledevice3 apps install a.ipa",
        "python3 -m pymobiledevice3 developer dvt screenshot a.png",
        "tidevice -u X install a.ipa",
        "open -a Simulator",
        "open -a Simulator --args -CurrentDeviceUDID X",
        "open /Applications/Xcode.app/Contents/Developer/Applications/Simulator.app",
        "frida -U -f com.a -l hook.js",
        "frida -Uf com.a",
        "frida-ps -Uai",
        "frida-trace -D X com.a",
        "objection -g com.a explore",
        "flutter emulators --launch Pixel_7",
        "patrol test -t integration_test/a_test.dart",
        "patrol test-without-building -d X",
        "patrol --flutter-command 'fvm flutter' test",
        "patrol test -d chrome -d X",
        "patrol test -d chrome,X",
        "patrol test -d macos",
        "npx detox test -c ios.sim",
        "npx cap run android",
        "npx @capacitor/cli run ios",
        "ionic capacitor run android -l",
        "cordova run android",
        "cordova emulate ios",
        "ns run android",
        "tns debug ios",
        "npx eas-cli build:run -p android",
        "dotnet build -t:Run -f net9.0-android",
        "dotnet test --framework net9.0-ios",
        "cargo apk run",
        "cargo +nightly dinghy -d android test",
        "cargo tauri android dev",
        "npx tauri ios dev",
        "mobilecli io tap 1,1 --device X",
        "npx mobilecli device reboot --device X",
        "agent-device open Contacts --platform ios",
        "npx agent-device@latest press @e2",
    ) { command -> assertContains(assertNotNull(denial(command)), "dawr claim") }

    @Test
    fun `calls that use no device pass`() = check(
        "fastboot devices",
        "fastboot --version",
        "android sdk list",
        "android emulator list",
        "android emulator create medium_phone",
        "android run --help",
        "android input --help",
        "android input tap --help",
        "android device hub -h",
        "android profiler heapdump --help",
        "android profiler session list --all",
        "android profiler session status",
        "android screen resolve --screenshot=ui.png --string='input tap #1'",
        "android docs search camera",
        "android describe",
        "android build",
        "avdmanager list avd",
        "avdmanager create avd -n X -k y",
        "bundletool build-apks --bundle=a.aab --output=a.apks",
        "java -version",
        "java -jar app.jar install-apks",
        "xcrun xctrace list devices",
        "xcrun xctrace record --template 'Time Profiler' --launch -- ./tool",
        "ios list",
        "ios --help",
        "pymobiledevice3 usbmux list",
        "python3 -m pytest",
        "python3 install.py",
        "tidevice list",
        "open .",
        "open app.xcodeproj",
        "frida ./a.out",
        "frida-ps",
        "frida-ps -D local",
        "objection patchapk -s a.apk",
        "objection explore --help",
        "flutter emulators",
        "flutter emulators --create --name x",
        "patrol doctor",
        "patrol test --device chrome",
        "patrol test --devices=Chrome",
        "patrol develop -dchrome",
        "patrol --flutter-command 'fvm flutter' build android",
        "npx detox build -c ios.sim",
        "npx cap sync",
        "npx cap open ios",
        "npx cap run android --list",
        "ionic serve",
        "ionic capacitor sync",
        "cordova run browser",
        "cordova build android",
        "ns build android",
        "eas build -p android",
        "dotnet build -f net9.0-android",
        "dotnet run",
        "dotnet test",
        "cargo run",
        "cargo test --target aarch64-linux-android",
        "cargo tauri dev",
        "cargo tauri ios init",
        "mobilecli devices",
        "agent-device devices",
        "agent-device open https://a.b --platform web",
        "./build.sh ios release",
        "./build.sh android run",
        "./gradlew :java:test",
        "cd ios && pod install",
        "cd android && ./gradlew assembleDebug",
        "fastlane test",
        "pytest tests",
    ) { command -> assertNull(denial(command)) }

    @Test
    fun `an ordinary word in front does not hide the device command of a script`() = check(
        "./run.sh ios adb install a.apk",
        "./run.sh java scrcpy",
    ) { command -> assertNotNull(denial(command)) }

    private val phone = Device("android:P", DeviceKind.ANDROID_REAL, "P", "Phone", null, DeviceState.ONLINE)

    @Test
    fun `nobody may stop what every agent needs, also not with a lease`() = check(
        "adb kill-server",
        "adb -P 5038 kill-server",
        "killall adb",
        "killall -9 Simulator",
        "killall -KILL qemu-system-aarch64",
        "killall -m 'qemu.*'",
        "sudo killall usbmuxd",
        "killall -9 com.apple.CoreSimulator.CoreSimulatorService",
        "pkill adb",
        "pkill -9 -f emulator",
        "pkill -f 'emulator.*Pixel'",
        "pkill -f 'adb.*logcat'",
        "pkill -x adb",
        "pkill -fi simulator",
        "pkill qemu",
        "pkill -l adb",
        "pkill -v node",
        "pkill --inverse node",
        "pkill --ignore-case ADB",
        "pkill --full 'adb shell'",
        "pkill -f Library/Android/sdk/emulator/emulator",
        "pkill -f Android/sdk/emulator",
        "pkill -f Android/Sdk/emulator/qemu",
        "pkill -f Library/Android/sdk/platform-tools/adb",
        "pkill -f /Users/sam/Library/Android/sdk/platform-tools",
        "pkill -f /opt/android/platform-tools/adb",
        "pkill -f \"\$ANDROID_HOME/emulator/emulator\"",
        "pkill -f \"\${ANDROID_HOME}/platform-tools/adb\"",
        "pkill -f ~/Library/Android/sdk/emulator",
        "pkill -f 'emulator.*-avd Medium_Phone'",
        "pkill -f 'qemu.*Medium_Phone'",
        "pkill -f '(emulator|qemu).*Medium_Phone'",
        "pkill -f '[e]mulator.*Medium_Phone'",
        "pkill -f 'emulator @Medium_Phone'",
        "pkill -f 'avd Medium_Phone'",
        "pkill -f 'adb shell'",
        "pkill -f 'adb -s'",
        "pkill -f 'am instrument'",
        "pkill -f 'node|adb install'",
        "taskkill /IM adb.exe /F",
        "launchctl remove com.apple.CoreSimulator.CoreSimulatorService",
        "osascript -e 'tell application \"Simulator\" to quit'",
        "osascript -e 'tell application id \"com.apple.iphonesimulator\" to quit'",
        "sh -c 'killall adb'",
    ) { command ->
        assertContains(assertNotNull(denial(command)), "cuts off every other agent")
        assertContains(assertNotNull(otherDeviceIn(listOf("sh", "-c", command), phone, listOf(phone))), "cuts off every other agent")
    }

    @Test
    fun `a pattern that names another device is blocked as well`() {
        val command = "pkill -f 'adb -s 10.0.0.9:5555 install'"
        assertContains(assertNotNull(denial(command)), "cuts off every other agent")
        assertNotNull(otherDeviceIn(listOf("sh", "-c", command), phone, listOf(phone)))
    }

    @Test
    fun `other processes may be stopped`() = check(
        "killall node",
        "killall -s adb",
        "killall Finder",
        "pkill -f 'expo start'",
        "pkill -f metro",
        "pkill -f firebase",
        "pkill -f 'cloud-firestore-emulator'",
        "pkill -x ad",
        "pkill --exact ad",
        "pkill -P 123 adb",
        "pkill -l",
        "pkill -f 'firebase.*emulator'",
        "pkill -f 'emulators:start'",
        "pkill -f 'firebase emulator'",
        "pkill -f 'java.*cloud-firestore-emulator-v1.19.jar'",
        "pkill -f simulator-server",
        "pkill -f /Users/sam/app/node_modules/.bin/vite",
        "pkill -f \"\$PWD/node_modules\"",
        "pkill -f \"\$PATTERN\"",
        "pkill -f adblock",
        "pkill -f avdmanager",
        "pkill -f 'python3 -m http.server'",
        "pkill -f gradle",
        "pkill -f vite",
        "pgrep adb",
        "kill 123",
        "launchctl list com.apple.CoreSimulator.CoreSimulatorService",
        "osascript -e 'tell application \"Finder\" to quit'",
        "osascript -e 'tell application \"CarPlay Simulator\" to quit'",
        "killall 'CarPlay Simulator'",
        "pkill -f 'CarPlay Simulator'",
        "open -a 'CarPlay Simulator'",
    ) { command -> assertNull(denial(command)) }

    @Test
    fun `a command that starts a device is told to use boot`() = check(
        "android emulator start Pixel_7",
        "flutter emulators --launch Pixel_7",
        "open -a Simulator",
        "open -a simulator",
        "mobilecli device boot --device X",
    ) { command -> assertContains(assertNotNull(denial(command)), "`dawr boot LEASE`") }

    @Test
    fun `a command that starts something else is told to use exec`() = check(
        "android profiler systemtrace start --package=com.a",
        "android profiler leakcanary start --package=com.a",
        "android input text start 'id=a'",
    ) { command -> assertContains(assertNotNull(denial(command)), "`dawr exec LEASE -- ") }

    @Test
    fun `the guard tells the Android CLI to name the device in the way that exec accepts`() {
        val hints = listOf(
            Triple("android device hub", "with `--device=\"{device}\"`.", "android device hub --device=P"),
            Triple("android input key back", "with `--device=\"{device}\"` right after `input`.", "android input --device=P key back"),
            Triple("android emulator stop", "with `\"{device}\"` after `stop`.", "android emulator stop P"),
        )
        for ((command, hint, followed) in hints) {
            assertContains(assertNotNull(denial(command)), "`dawr exec LEASE -- $command`. Name the device there $hint Do not work around this.")
            assertNotNull(otherDeviceIn(command.split(' '), phone, listOf(phone)), command)
            assertNull(otherDeviceIn(followed.split(' '), phone, listOf(phone)), followed)
        }
        listOf("android emulator start Pixel_7", "android emulator remove Pixel_7").forEach { assertEquals(false, "Name the device" in denial(it).orEmpty(), it) }
    }

    @Test
    fun `the event log does not get the text that the Android CLI types`() = check(
        "android input text hunter2 'id=password'",
        "android input --device=X text 'my hunter2' 'id=a' --submit",
        "android input text --submit 'my hunter2' 'id=a'",
    ) { command -> assertEquals(false, "hunter2" in shown(ToolCall(emptyList(), words(command), words(command)))) }

    private fun words(command: String) = shellCommands(command).single().words
}
