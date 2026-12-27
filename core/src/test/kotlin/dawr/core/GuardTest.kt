package dawr.core

import org.junit.jupiter.api.assertTimeoutPreemptively
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GuardTest {
    /** Runs [test] on every command, and names all that fail. */
    private fun check(vararg commands: String, test: (command: String) -> Unit) =
        assertEquals(emptyList(), commands.filter { runCatching { test(it) }.isFailure })

    @Test
    fun `a device command behind a tool that prepares a project is blocked`() = check(
        "mise exec -- adb install app.apk",
        "mise x node@24 -- npx expo run:ios",
        "mise exec tuist@4.1.0 -- tuist test",
        "mise -C app exec -- flutter run -d X",
        "mise x -C app --jobs 2 -- adb shell",
        "mise exec -c 'cd app && adb install app.apk'",
        "mise x node@24 --command \"adb shell\"",
        "mise exec --command='adb shell'",
        "bundle exec adb install app.apk",
        "bundle exec --gemfile=a/Gemfile adb shell",
        "bundle exec sh -c 'xcrun simctl boot X'",
        "uv run adb shell",
        "uv run -- adb shell",
        "uv run python app_profiler.py -p com.example.app",
        "uv run app_profiler.py -p com.example.app",
        "uv run --with protobuf --python 3.12 record_android_trace -t 10s sched",
        "uv --directory tools run -p 3.12 python3 -m pymobiledevice3 apps list",
        "uv run -m pymobiledevice3 apps list",
        "uv tool run pymobiledevice3 apps list",
        "uv tool run --from tidevice tidevice install a.ipa",
        "uvx pymobiledevice3 syslog live",
        "uvx pymobiledevice3@latest syslog live",
        "uvx --from 'pymobiledevice3>4' pymobiledevice3 syslog live",
        "uv run --link-mode copy adb shell",
        "uv run --python-preference only-managed adb shell",
        "uv run --python-fetch manual adb shell",
        "uvx --trusted-host h pymobiledevice3 syslog live",
        "uvx --config-settings a=b pymobiledevice3 syslog live",
        "uv run --resolution lowest adb shell",
        "uvx --prerelease allow pymobiledevice3 syslog live",
        "uvx -c c.txt pymobiledevice3 syslog live",
        "uvx --exclude-newer 2026-01-01 --torch-backend auto pymobiledevice3 syslog live",
        "bundle exec --gemfile a/Gemfile adb shell",
        "bundle e adb shell",
        "bundle ex adb shell",
        "bundle exe adb shell",
        "bundler exec adb shell",
        "cd app && FOO=1 mise exec -- adb shell",
        "./ci.sh mise exec -- adb shell",
    ) { command -> assertNotNull(denial(command)) }

    @Test
    fun `other commands of such a tool pass`() = check(
        "mise",
        "bundle",
        "uv",
        "uvx",
        "mise install",
        "mise exec -- npm test",
        "mise exec node@24 -- adb devices",
        "mise exec -c 'node -v && ls'",
        "mise exec",
        "mise use adb",
        "mise run adb",
        "bundle install",
        "bundle exec pod install",
        "bundle exec fastlane test",
        "bundle exec",
        "bundle add adb",
        "uv sync",
        "uv add adb",
        "uv run pytest",
        "uv run --with adb pytest tests",
        "uv run --refresh-package adb pytest",
        "uv run --no-editable-package adb pytest",
        "bundle exec --gemfile adb pod install",
        "bundler exec pod install",
        "uv run main.py adb install",
        "uv run",
        "uv tool install pymobiledevice3",
        "uv tool list",
        "uvx ruff check",
        "uvx --with adb ruff check",
        "uvx pymobiledevice3 usbmux list",
        "uv pip install scrcpy",
    ) { command -> assertNull(denial(command)) }

    @Test
    fun `the answer says how Flutter, Patrol and Maestro name the device`() {
        val flutter = "Name the device there with `-d \"{device}\"`."
        assertContains(assertNotNull(denial("patrol test")), flutter)
        assertContains(assertNotNull(denial("flutter run")), flutter)
        assertContains(assertNotNull(denial("cd app && flutter test integration_test")), flutter)
        assertContains(assertNotNull(denial("flutter run -d chrome -d all")), flutter)
        assertContains(assertNotNull(denial("maestro test a.yaml")), "Name the device there with `--device \"{device}\"` right after `maestro`.")
        listOf("flutter run -d macos", "patrol test -d macos", "flutter emulators --launch a", "maestro -p web test a.yaml", "maestro start-device --platform android")
            .forEach { assertFalse("Name the device" in assertNotNull(denial(it), it), it) }
        assertNull(denial("flutter run -d Chrome"))
    }

    @Test
    fun `the answer keeps the tool that prepares the project`() {
        assertContains(assertNotNull(denial("mise exec -- adb shell ls")), "then `dawr exec LEASE -- mise exec -- adb shell ls`")
        assertContains(assertNotNull(denial("uv run --with a app_profiler.py -p x")), "then `dawr exec LEASE -- uv run --with a app_profiler.py -p x`")
        assertContains(assertNotNull(denial("mise exec -c 'adb shell ls'")), "No lease for `adb shell ls`")
    }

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
        "xcrun devicectl -t 10 device reboot --device X",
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
    fun `a wrapper is checked by the program that it starts`() {
        check(
            "sudo -u git adb shell",
            "sudo FOO=1 adb shell",
            "timeout -k 5 -s KILL 30 adb shell",
            "nice -n 10 adb shell",
            "nice -10 adb shell",
            "env -u A -i B=1 adb shell",
            "stdbuf -oL adb logcat",
            "stdbuf -o L adb logcat",
            "caffeinate -i -t 60 adb shell",
            "xargs -I {} -P 4 adb -s {} shell",
            "watch -n 5 'adb shell dumpsys battery | head'",
            "parallel -j 2 'adb -s {} install app.apk' ::: A B",
            "parallel ::: 'adb shell'",
            "script -q /dev/null adb logcat",
            "arch -arm64 adb shell",
            "perl -e 'alarm shift; exec @ARGV' 600 ./gradlew connectedCheck",
            "sudo nice -n 5 timeout 30 adb shell",
            "trap 'adb shell am force-stop app' EXIT",
        ) { command -> assertNotNull(denial(command)) }
        check(
            "timeout 300 brew install scrcpy",
            "sudo cp build/adb /usr/local/bin/",
            "sudo rm -rf /opt/scrcpy",
            "time sdkmanager --install emulator platform-tools",
            "timeout 60 pytest tests/maestro",
            "sudo -u adb ls",
            "watch -n 5 'ls adb'",
            "perl -e 'print 1' adb shell",
            "perl script.pl adb shell",
            "script -q log.txt ls adb",
            "timeout 5",
            "sudo -u",
            "trap - EXIT",
        ) { command -> assertNull(denial(command)) }
    }

    @Test
    fun `a tool in a variable is found`() {
        check(
            "ADB=~/sdk/platform-tools/adb; \$ADB install app.apk",
            "ADB=~/sdk/platform-tools/adb\n\"\$ADB\" install app.apk",
            "ADB=adb && \${ADB} shell",
            "export ADB=adb; timeout 30 \$ADB shell",
            "ADB='/Users/me/My SDK/adb'; \"\$ADB\" shell",
            "ADB=\"adb -s PHONE\"; \$ADB shell",
            "SDK=/opt/sdk; ADB=\$SDK/platform-tools/adb; \$ADB shell",
            "\${ADB:-adb} shell",
            "\$ADB shell",
            "RUN='npx expo run:ios'; \$RUN",
            "C='adb shell ls'; bash -c \"\$C\"",
            "if true; then A=adb; fi; \$A shell",
        ) { command -> assertNotNull(denial(command)) }
        check(
            "ADB=adb; echo \$ADB shell",
            "ADB=adb; \$ADB devices",
            "MESSAGE='adb install'; git commit -m \"\$MESSAGE\"",
            "\$EDITOR adb",
            "x=1; \$x",
            "\$HOME/bin/tool adb",
        ) { command -> assertNull(denial(command)) }
    }

    @Test
    fun `the message keeps the braces that a name needs`() {
        assertContains(denial("adb push \${NAME}_1 \${NAME}")!!, "`adb push \${NAME}_1 \$NAME`")
    }

    @Test
    fun `a script that gets a command as its arguments runs it`() {
        check(
            "tools/accept.sh ./gradlew connectedDebugAndroidTest",
            "timeout 60 tools/accept.sh --retry 3 adb install app.apk",
            "bash tools/accept.sh adb install app.apk",
            "\"\$T/queue.sh\" bash -c \"xcrun simctl install X app\"",
            "./queue.sh timeout 5 adb shell ls",
            "./queue.sh npx expo run:ios",
        ) { command -> assertNotNull(denial(command)) }
        check(
            "tools/accept.sh ./gradlew assembleDebug",
            "./check.sh adb",
            "./build.sh android ios",
            "./commit.sh 'adb shell ls'",
            "cat notes.sh adb shell",
        ) { command -> assertNull(denial(command)) }
        assertContains(denial("timeout 60 tools/accept.sh -r adb install a.apk")!!, "-- tools/accept.sh -r adb install a.apk`")
    }

    @Test
    fun `a tool that the command looks up is found`() {
        check(
            "ADB=\$(which adb); \$ADB install app.apk",
            "ADB=\"\$(command -v adb)\"; \"\$ADB\" shell ls",
            "ADB=`which adb`; \$ADB shell",
            "ADB=\${ADB:-\$(which adb)}; \$ADB shell",
            "ADB=\$(which adb || echo /opt/sdk/adb); \$ADB shell",
            "ADB=\$(find ~/Library -name adb | head -1); \$ADB shell",
            "ADB=\"\$(brew --prefix)/bin/adb\"; \$ADB shell",
            "ADB=\$(ls -d /opt/sdk/*/adb) && timeout 5 \"\$ADB\" shell",
            "\$(which adb) shell ls",
            "\"\$(command -v adb)\" shell ls",
            "`which adb` shell ls",
            "EMU=\$(which emulator); \$EMU -avd X",
            "TOOL=\$(type -p adb); \$TOOL shell",
            "sh -c \"\$(cat <<'EOF'\nadb shell ls\nEOF\n)\"",
            "CMD=\$(echo adb shell ls); \$CMD",
            "ADB=(adb -s PHONE); \"\${ADB[@]}\" shell",
            "cmd=(npx expo run:ios)\n\${cmd[@]}",
            "files=(\$(adb shell ls))",
            "cmd=(adb -s PHONE)\ncmd+=(shell ls)\n\"\${cmd[@]}\"",
            "declare -a cmd=(adb # the tool\n shell ls); \"\${cmd[@]}\"",
            "CMD=adb; CMD+=' shell ls'; \$CMD",
            "ADB=\"\${ADB:-\${ANDROID_HOME:-\$HOME/Library/Android/sdk}/platform-tools/adb}\"; \"\$ADB\" shell",
            "TOOL=\${TOOL:-\${SDK}/adb}; \$TOOL shell",
            "\${ADB:?set it} shell ls",
            "\${CMD:-adb shell} ls",
            "X=\${Y:-a; b | c}; adb shell",
            "X=\${Y%%)*}; adb shell",
            "echo \${#files[@]} && adb shell",
            "echo \${X:-\$(adb shell ls)}",
            "echo '\${' ; adb shell",
            "ADB=\$SOME_PATH; \$ADB shell",
            "T=\$ADB; \$T shell",
            "RUN=\$(command -v timeout || command -v gtimeout); \$RUN 5 adb shell",
            "\$(xcrun -f simctl) boot X",
            "\$(find ~/Library -name adb | head -1) shell ls",
            "ADB=\$(if true; then which adb; fi); \$ADB shell",
        ) { command -> assertNotNull(denial(command)) }
        check(
            "ADB=\$(which adb)",
            "ADB=\$(which adb); \$ADB devices",
            "ADB=\$(which adb); echo \"\$ADB\"",
            "TOOL=adb; TOOL=\$(pick); \$TOOL shell",
            "tools=(adb emulator)",
            "files=(build/adb x) ; ls \"\${files[@]}\"",
            "VERSION=\$(git describe); echo \$VERSION adb",
            "\$(which python3) adb.py",
            "OUT=\$(xcrun simctl list runtimes); \$OUT boot",
            "echo \${X:-a; adb shell}",
            "sh build.sh -clean 'adb shell'",
            "sh build.sh -c 'adb shell'",
            "sh build.sh <<EOF\nadb shell\nEOF",
        ) { command -> assertNull(denial(command)) }
    }

    @Test
    fun `a here-document runs its substitutions unless its end is quoted`() {
        check(
            "cat > report.md <<EOF\nDevice: \$(adb shell getprop ro.product.model)\nEOF",
            "cat > report.md <<EOF\nIt's `adb shell getprop`\nEOF",
            "cat <<-EOF\n\t\"\$(adb shell)\n\tEOF",
        ) { command -> assertNotNull(denial(command)) }
        check(
            "cat > report.md <<'EOF'\nDevice: \$(adb shell getprop ro.product.model)\nEOF",
            "cat > report.md <<\"EOF\"\n`adb shell`\nEOF",
            "cat > report.md <<\\EOF\n`adb shell`\nEOF",
            "cat > report.md <<EOF\nRun \\\$(adb shell) or \\`adb shell\\`\nEOF",
        ) { command -> assertNull(denial(command)) }
    }

    @Test
    fun `quotes and brackets do not hide the next command`() {
        check(
            "git commit -m \$'it\\'s done' && adb install app.apk",
            "echo \$'a\\\\' ; adb shell",
            "if (( i << 2 )); then ls; fi\nadb shell",
            "echo \$(( (1 + 2) * (3) )); adb shell",
            "((adb shell) && (ls))",
            "echo \$((adb shell) | cat)",
            "if (( \$(adb shell getprop sys.boot_completed) == 1 )); then echo ok; fi",
            "echo \$(( \$(adb shell cat /proc/uptime | cut -d. -f1) / 60 ))",
            "echo \"\$(( 1 + \$(( `adb shell echo 1` )) ))\"",
            "for (( i = 0; i < \$(adb devices -l | wc -l; adb shell ls); i++ )); do ls; done",
            "function reset { adb shell am force-stop app; }; reset",
            "reset() { adb shell am force-stop app; }; reset",
            "coproc adb logcat",
            "(cd app) && (ls; (adb shell ls))",
            "(cd app); f() { (adb shell ls) }",
            "bash -eo pipefail -c 'adb shell ls'",
            "bash -c -e 'adb shell ls'",
            "bash -s -- fast <<EOF\nadb shell ls\nEOF",
            "cat > notes.md <<EOF\n\$(( \$(adb shell echo 1) + 1 ))\nEOF",
        ) { command -> assertNotNull(denial(command)) }
        check(
            "echo \$'it\\'s; adb shell'",
            "(( adb = 1 )); ls",
        ) { command -> assertNull(denial(command)) }
    }

    @Test
    fun `a shell is checked by the script that the text shows`() {
        check(
            "sh ./gradlew connectedDebugAndroidTest",
            "bash gradlew installDebug",
            "bash -x -o pipefail ./gradlew installDebug",
            "echo 'adb shell ls' | sh",
            "printf 'adb shell\\n' | bash -s",
            "cat <<'EOF' | bash\nadb shell\nEOF",
            "cat <<EOF | sudo bash -x\nadb shell\nEOF",
        ) { command -> assertNotNull(denial(command)) }
        check(
            "sh ./gradlew assembleDebug",
            "echo 'adb shell ls' | bash ./run.sh",
            "echo 'adb shell ls' | cat",
            "echo 'adb shell ls' || sh",
            "cat script.sh | bash",
        ) { command -> assertNull(denial(command)) }
    }

    @Test
    fun `an app run is found with a version, a scope, a workspace and through a script`() {
        check(
            "npx expo@latest run:android",
            "npx -y expo@54 run:ios",
            "npx react-native@latest run-ios",
            "pnpm dlx expo@latest run:ios",
            "npx @expo/cli run:ios",
            "npx @expo/cli@54.0.1 run:ios",
            "npx @react-native-community/cli@latest run-android",
            "/opt/openjdk@21/bin/adb shell",
            "yarn workspace app ios",
            "npm start -- --android",
            "npm run start -- --ios",
            "yarn start --android",
            "npm exec expo run:ios",
            "yarn workspace app expo run:ios",
            "yarn workspace mobile react-native run-android",
            "yarn workspace app run ios",
            "yarn workspace app exec expo run:ios",
            "yarn workspace @scope/app expo@latest run:ios",
            "pnpm --filter mobile expo run:ios",
            "pnpm -C app exec react-native run-ios",
            "npm --prefix app run ios",
            "npx -c 'expo run:ios'",
            "npm exec --call 'expo run:ios'",
            "bash -ce 'adb shell'",
            "unbuffer adb logcat",
            "flutter logs",
        ) { command -> assertNotNull(denial(command)) }
        check(
            "npx create-expo-app@latest app",
            "npx @scope/adb-docs build",
            "npm start",
            "yarn start -i",
            "yarn workspace ios build",
            "yarn workspace android",
            "yarn workspace app test",
        ) { command -> assertNull(denial(command)) }
    }

    @Test
    fun `short forms use a device, and questions about them do not`() {
        check("./gradlew cAT", "./gradlew :app:cDAT", "./gradlew iD", "flutter test -dSERIAL") { command -> assertNotNull(denial(command)) }
        check(
            "./gradlew help --task connectedCheck",
            "./gradlew connectedCheck --dry-run",
            "./gradlew -m installDebug",
            "dawr add --help",
            "dawr ui --help",
            "flutter run -dchrome",
        ) { command -> assertNull(denial(command)) }
    }

    @Test
    fun `a long command ends quickly`() {
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            assertNotNull(denial("find . -exec ".repeat(50) + "adb shell"))
            assertNull(denial("find . -exec ".repeat(50) + "ls"))
            assertNull(denial("find . -exec ls {} \\; " + "-exec ls {} \\; ".repeat(20_000)))
            assertNull(denial("\${A:-".repeat(100_000)))
            assertNull(denial("abcde".zipWithNext { name, next -> "$name='x ${"\$$next".repeat(400)}'; " }.joinToString("") + "echo \$a"))
            assertNull(denial("\$((".repeat(50) + "1" + "))".repeat(50)))
            assertNull(denial("a=xx; " + "a=\$a\$a; ".repeat(200)))
            assertNull(denial("echo " + "adb ".repeat(100_000)))
            assertNotNull(denial("echo '" + "x".repeat(1_000_000) + "'; adb shell"))
        }
    }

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
        "xcrun simctl --profiles folder list",
        "xcrun devicectl -t 10 list devices",
        "xcrun devicectl --json-output devices.json list devices",
        "emulator -version",
        "emulator -webcam-list",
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
    fun `a command in another terminal needs a lease too`() {
        check(
            "tmux new -d 'adb install app.apk'",
            "tmux new-session -d -s work -x 200 -y 50 'cd app && ./gradlew connectedCheck'",
            "tmux new-session -d -s work adb install app.apk",
            "tmux -L agents -f /dev/null new -d 'dawr add mac'",
            "tmux new -d -s work \\; send-keys -t work 'adb shell' Enter",
            "tmux new -d; tmux send-keys -t work 'adb install app.apk' Enter",
            "tmux send-keys -t work adb Space install Space app.apk C-m",
            "tmux send -t work 'cd app' Enter 'adb install app.apk' Enter",
            "tmux split-window -h -t work 'adb logcat'",
            "tmux respawn-pane -k -t work.1 'adb logcat'",
            "tmux run-shell -b 'adb install app.apk'",
            "tmux split 'adb logcat'",
            "tmux split-w -h adb logcat",
            "tmux send-k -t work 'adb shell' Enter",
            "tmux -c 'adb shell'",
            "tmux display-popup -E -w 80% 'adb shell'",
            "tmux popup -d /tmp 'adb logcat'",
            "tmux if-shell 'adb install app.apk' ''",
            "tmux if -b true 'split-window -h \"adb logcat\"'",
            "tmux run-shell -d 5 'adb install app.apk'",
            "tmux new -f ignore-size 'adb shell'",
            "tmux new -dsname 'adb shell'",
            "tmux new -sname -x200 'adb shell'",
            "tmux send-keys 'cd app' enter 'adb shell' enter",
            "screen -dm adb install app.apk",
            "screen -dmS work bash -c 'adb install app.apk'",
            "screen -S work -t title -L adb shell",
            "screen -L -Logfile /tmp/log -dm adb shell",
            "screen -dmS work -L -Logfile /tmp/log adb shell",
            "screen -L -Logfile /tmp/log -dmS work bash -c 'adb shell'",
            "screen -Logfile /tmp/log -dm ./gradlew connectedCheck",
            "screen -dmSwork adb shell",
            "screen -h 5000 -dm adb shell",
            "screen -RR work -dm adb shell",
            "screen -S work -X stuff 'adb install app.apk\\n'",
            "screen -S work -p 0 -X stuff 'dawr add mac^M'",
            "screen -S work -X stuff $'adb install app.apk\\n'",
            "screen -S work -X screen adb logcat",
            "expect -c 'spawn adb shell; interact'",
            "expect -c 'spawn bash; exp_send \"adb shell\\r\"'",
            "expect -c 'set timeout 5' -c 'spawn -noecho adb shell'",
            "expect -c 'spawn bash; expect \"$ \"; send \"adb install app.apk\\r\"; interact'",
            "expect <<'EOF'\nspawn adb shell\nexpect eof\nEOF",
        ) { command -> assertNotNull(denial(command)) }
        assertContains(assertNotNull(denial("tmux new -d 'adb install app.apk'")), "No lease for `adb install app.apk`.")
        check("tmux new -d -e DAWR_HOME=/tmp/x 'dawr status'", "tmux setenv -g DAWR_HOME /tmp/x", "screen -S work -X setenv DAWR_HOME /tmp/x") { command ->
            assertContains(assertNotNull(denial(command)), "Do not set DAWR_HOME.")
        }
    }

    @Test
    fun `another terminal is fine without a device`() = check(
        "tmux", "tmux ls", "tmux new -d -s adb", "tmux kill-session -t emulator", "tmux attach -t adb", "tmux capture-pane -p -t adb | tail -5",
        "tmux new -d 'dawr exec 1-abc -- adb install app.apk'", "tmux send-keys -t work 'dawr exec 1-abc -- adb shell' Enter", "tmux send-keys -t adb C-c",
        "tmux new -d -s work -c adb 'npm test'", "tmux send-keys -t work 'adb devices' Enter", "tmux rename-window adb",
        "tmux display 'adb shell'", "tmux display-message -p 'adb shell'", "tmux show-environment -g DAWR_HOME", "tmux set-option -g status-left 'adb shell'",
        "tmux split -h", "tmux splitw -t adb", "tmux select-pane -t adb", "tmux if-shell 'test -f x' 'split-window -h'", "tmux send-keys -tadb C-c", "tmux new -s adb -c adb 'npm test'",
        "screen -list emulator", "screen -ls scrcpy", "screen -wipe emulator", "screen -dRR emulator", "screen -RR scrcpy", "screen -D -RR scrcpy", "screen -x scrcpy",
        "screen -L -Logfile adb -dmS work npm test", "screen -ls", "screen -r adb", "screen -dmS adb npm test", "screen -S adb -X quit", "screen -dm dawr exec 1-abc -- adb install app.apk",
        "expect -c 'spawn ssh host; expect \"password:\" { send \"adb\\r\" }'", "expect login.exp adb shell", "expect -c 'spawn dawr exec 1-abc -- adb shell; interact'",
    ) { command -> assertNull(denial(command)) }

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
    fun `the app in a terminal is for people`() = check(
        "dawr ui", "/opt/bin/dawr ui", "bash -c 'dawr ui'", "env -u CLAUDECODE dawr ui", "script -q /dev/null dawr ui", "nohup dawr ui &", "sleep 1; dawr ui",
        "tmux new -d 'dawr ui'", "tmux split dawr ui", "tmux send-keys -t work 'dawr ui' Enter", "screen -dm dawr ui", "expect -c 'spawn dawr ui; interact'",
    ) { command -> assertContains(assertNotNull(denial(command)), "`dawr ui` is for people.") }

    @Test
    fun `a shell reads the same words from the advice`() {
        fun advice(command: String) = assertNotNull(denial(command), command).substringAfter("then `dawr exec LEASE -- ").substringBeforeLast("`. ")

        assertEquals("adb shell 'input text hello; ls'", advice("cd app && adb shell \"input text hello; ls\""))
        assertEquals("maestro test 'my flow.yaml'", advice("maestro test \"my flow.yaml\"").substringBefore("`. "))
        assertEquals("patrol --flutter-command 'fvm flutter' test", advice("patrol --flutter-command 'fvm flutter' test").substringBefore("`. "))
        listOf(
            "adb shell 'cd /sdcard; ls'", "adb shell \"it's; ls\"", "adb shell 'a>b'", "adb shell 'a<b'", "adb shell setprop debug.a ''", "adb shell input text '#1'", "adb shell 'a\nb'",
            "adb shell 'a  b'", "adb shell a\\;b", "adb shell 'a|b'", "adb shell 'a&b'", "adb shell 'echo `ls`'", "adb shell 'echo $(ls)'", "adb shell 'a\\b'", "adb shell 'echo \"a b\"'",
        ).forEach { command -> assertEquals(shellCommands(command).single().words, shellCommands(advice(command)).singleOrNull()?.words, command) }
        listOf("adb install build/*.apk", "adb -s \$SERIAL shell ls", "adb push ~/a.txt /sdcard/", "adb shell input text a#1").forEach { assertEquals(it, advice(it)) }
    }

    @Test
    fun `the message says what to run`() {
        assertEquals(
            "No lease for `adb install app.apk`. Run `dawr claim --platform android --owner \"YOUR NAME\" --purpose \"YOUR TASK\"`, then `dawr exec LEASE -- adb install app.apk`. " +
                "Do not work around this.",
            denial("cd x && adb install app.apk"),
        )
        assertContains(assertNotNull(denial("xcrun simctl boot X")), "dawr claim --platform ios ")
        assertContains(assertNotNull(denial("emulator -avd Pixel_7")), "`dawr boot LEASE`")
        assertContains(assertNotNull(denial("adb kill-server")), "cuts off every other agent")
        assertContains(assertNotNull(denial("xcrun simctl boot X")), "`xcrun simctl boot X`")
        assertEquals(
            "No lease for `npx expo run:ios`. Run `dawr claim --platform ios --owner \"YOUR NAME\" --purpose \"YOUR TASK\"`, then `dawr exec LEASE -- npx expo run:ios`. " +
                "Name the device there with `--device \"{device}\"`, or with `--udid \"{device}\"` for React Native on iOS. Do not work around this.",
            denial("npx expo run:ios"),
        )
        assertContains(assertNotNull(denial("npx expo start --ios")), "Use `expo run:ios --device \"{device}\"`")
        assertContains(assertNotNull(denial("flutter run")), "dawr claim --owner")
    }
}
