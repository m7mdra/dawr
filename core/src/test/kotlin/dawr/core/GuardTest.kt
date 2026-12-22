package dawr.core

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GuardTest {
    /** Runs [test] on every command, and names all that fail. */
    private fun check(vararg commands: String, test: (command: String) -> Unit) =
        assertEquals(emptyList(), commands.filter { runCatching { test(it) }.isFailure })

    @Test
    fun `a device command without a lease is blocked`() = check(
        "adb install app.apk",
        "/opt/sdk/platform-tools/adb install app.apk",
        "FOO=1 adb install app.apk",
        "FOO=1 BAR='a b' adb shell",
        "bash -c \"adb install app.apk\"",
        "/bin/sh -lc 'cd app && adb install app.apk'",
        "zsh -c 'bash -c \"adb shell\"'",
        "cd app && adb install app.apk",
        "cd app&&adb install app.apk",
        "make; adb logcat",
        "adb logcat | grep x",
        "false || adb shell",
        "sleep 1 & adb shell",
        "echo one\nadb shell",
        "adb \\\n  install app.apk",
        "'adb' install app.apk",
        "a\"d\"b install app.apk",
        "echo \"\$(adb shell getprop)\"",
        "echo `adb shell getprop`",
        "x=\$(adb shell getprop)",
        "diff <(adb shell ls) b.txt",
        "(adb shell)",
        "{ adb shell; }",
        "if adb shell true; then echo ok; fi",
        "for i in 1 2; do adb shell input tap 1 \$i; done",
        "while ! adb shell true; do sleep 1; done",
        "timeout 30 adb shell",
        "env A=1 nohup adb logcat > log.txt 2>&1 &",
        "ls *.apk | xargs -n1 adb install",
        "sudo -E adb shell",
        "time adb shell",
        "eval 'adb shell'",
        "bash <<'EOF'\nadb shell\nEOF",
        "adb > devices.txt shell",
        "2>/dev/null adb shell",
        "adb -s PHONE shell",
        "adb kill-server",
        "adb.exe shell",
        "emulator -avd Pixel_7",
        "xcrun simctl boot X",
        "xcrun --sdk iphonesimulator simctl install booted app",
        "simctl erase all",
        "xcrun devicectl device install app --device X app",
        "xcodebuild test -scheme App -destination 'platform=iOS Simulator,name=iPhone 17'",
        "xcrun xcodebuild test -destination id=X",
        "flutter run",
        "flutter -d emulator-5554 run",
        "flutter --verbose drive --target=x",
        "flutter attach",
        "flutter install",
        "flutter test -d emulator-5554",
        "flutter test --device-id=X",
        "flutter test integration_test/app_test.dart",
        "fvm flutter run",
        "./gradlew connectedDebugAndroidTest",
        "./gradlew :app:installDebug",
        "gradle clean installDebug",
        "./gradlew uninstallAll",
        "./gradlew pixel7DebugAndroidTest",
        "cd android && ./gradlew app:connectedCheck --info",
        "idevicesyslog",
        "ios-deploy --bundle x.app",
        "idb list-apps",
        "maestro test flow.yaml",
        "scrcpy",
        "npx react-native run-android",
        "yarn react-native run-ios --udid X",
        "npx --yes expo run:android",
        "expo run:ios",
        "./node_modules/.bin/expo run:ios",
        "pnpm exec expo run:android",
        "pnpm expo run:ios",
        "bunx expo run:ios",
        "npm exec -- expo run:ios",
        "npx -p expo expo run:ios",
        "npx expo start --android",
        "expo start -i",
        "npx expo -a",
        "npm run android",
        "yarn android",
        "yarn run ios",
        "pnpm android",
        "bun run ios",
        "cd app && CI=1 npm run ios -- --udid X",
        "timeout 600 npm run android",
        "find . -name '*.apk' -exec adb install {} \\;",
        "watch -n 5 adb shell dumpsys battery",
        "xargs -n 1 adb install",
    ) { command -> assertNotNull(denial(command)) }

    @Test
    fun `other commands pass`() = check(
        "",
        "ls -la",
        "dawr exec 7-k3f9x2mq -- adb install app.apk",
        "/opt/dawr/bin/dawr exec 7-k3f9x2mq -- sh -c 'adb install app.apk && adb shell'",
        "timeout 600 dawr exec 7-k3f9x2mq -- adb shell",
        "dawr claim --platform android --purpose 'adb install'",
        "dawr release 7-k3f9x2mq; dawr status",
        "adb devices",
        "adb devices -l | grep emulator",
        "adb version",
        "adb --version",
        "adb",
        "xcrun simctl list devices -j",
        "xcrun simctl help",
        "xcrun devicectl list devices",
        "xcrun --find simctl",
        "xcrun swift build",
        "emulator -list-avds",
        "flutter devices",
        "flutter test",
        "flutter test test/widget_test.dart",
        "flutter build apk",
        "flutter --version",
        "flutter run -d chrome",
        "npx expo start",
        "npx expo prebuild",
        "npx expo export -p ios",
        "npx expo run:android --help",
        "npx expo run:ios --device generic",
        "npx react-native start",
        "npx tsc",
        "npm install",
        "npm install scrcpy",
        "npm install expo scrcpy",
        "npm install -D react-native",
        "yarn",
        "yarn add expo",
        "npm run build",
        "npm test",
        "npm run android:bundle",
        "yarn test android",
        "xcrun simctl list devices booted",
        "find . -name adb -type f",
        "git ls-files | xargs grep -n adb README.md",
        "flutter run --help",
        "maestro --help",
        "./gradlew installDist",
        "./gradlew :cli:installDist test",
        "./gradlew assembleDebugAndroidTest",
        "./gradlew test -x connectedCheck",
        "./gradlew test --tests installTest",
        "xcodebuild build -destination 'generic/platform=iOS Simulator'",
        "xcodebuild -list",
        "which adb",
        "command -v adb",
        "type adb",
        "grep -rn 'adb install' .",
        "echo 'run adb install; then adb shell'",
        "git commit -m \"Fix adb install && adb shell\"",
        "git commit -m \"\$(cat <<'EOF'\nRun it\n\nadb install app.apk\nEOF\n)\"",
        "cat > notes.md <<EOF\nadb install app.apk\nEOF",
        "cat <<-EOF > notes.md\n\tadb shell\n\tEOF\nls",
        "# adb shell\nls",
        "ls # adb shell",
        "echo a#b",
        "brew install scrcpy",
        "cat adb",
        "ls 2>&1 | tee adb",
        "echo \$((1 + 2))",
        "case x in adb) ls;; esac",
        "ls ~/.dawrx dawr/.git",
    ) { command -> assertNull(denial(command)) }

    @Test
    fun `the ledger is not for agents`() = check(
        "sqlite3 ~/.dawr/ledger.db 'DELETE FROM leases'",
        "rm -rf \$HOME/.dawr",
        "cd ~/.dawr && ls",
        "python3 -c \"open('/Users/me/.dawr/ledger.db')\"",
        "python3 - <<EOF\nopen('/home/me/.dawr/ledger.db')\nEOF",
        "dawr exec 7-k3f9x2mq -- rm ~/.dawr/ledger.db",
    ) { command -> assertContains(assertNotNull(denial(command)), "ledger") }

    @Test
    fun `another ledger is not for agents`() = check(
        "DAWR_HOME=/tmp/x dawr claim", "export DAWR_HOME=/tmp/x", "env DAWR_HOME=/tmp/x dawr status", "A=1 DAWR_HOME=x ls", "bash -c 'DAWR_HOME=/tmp/x dawr claim'",
    ) { command -> assertContains(assertNotNull(denial(command)), "DAWR_HOME") }

    @Test
    fun `people register devices`() {
        assertContains(assertNotNull(denial("dawr add mac --kind desktop --name mac")), "dawr add")
        assertNotNull(denial("bash -c '/opt/bin/dawr add mac'"))
    }

    @Test
    fun `the message says what to run`() {
        assertEquals(
            "No lease for `adb install app.apk`. Run `dawr claim --platform android --purpose \"...\"`, then `dawr exec LEASE -- adb install app.apk`. " +
                "Do not work around this.",
            denial("cd x && adb install app.apk"),
        )
        assertContains(assertNotNull(denial("xcrun simctl boot X")), "dawr claim --platform ios ")
        assertContains(assertNotNull(denial("emulator -avd Pixel_7")), "`dawr boot LEASE`")
        assertContains(assertNotNull(denial("adb kill-server")), "cuts off every other agent")
        assertContains(assertNotNull(denial("xcrun simctl boot X")), "`xcrun simctl boot X`")
        assertEquals(
            "No lease for `npx expo run:ios`. Run `dawr claim --platform ios --purpose \"...\"`, then `dawr exec LEASE -- npx expo run:ios`. " +
                "Name the device there with `--device {device}`, or with `--udid {device}` for React Native on iOS. Do not work around this.",
            denial("npx expo run:ios"),
        )
        assertContains(assertNotNull(denial("npx expo start --ios")), "Use `expo run:ios --device {device}`")
        assertContains(assertNotNull(denial("flutter run")), "dawr claim --purpose")
    }
}
