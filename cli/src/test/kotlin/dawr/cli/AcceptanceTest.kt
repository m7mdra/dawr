package dawr.cli

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.sql.DriverManager
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** Runs the installed launcher as its own process. */
class AcceptanceTest {
    @TempDir
    lateinit var temp: Path

    private val home get() = temp.resolve("home")

    /** Fake device tools come first on PATH, so no test can reach a real one. */
    private val tools by lazy { Files.createDirectory(temp.resolve("tools")).also { folder -> listOf("adb", "emulator", "xcrun").forEach { fake(folder, it, "exit 1") } } }

    private fun fake(folder: Path, name: String, script: String) {
        val file = folder.resolve(name)
        file.writeText("#!/bin/sh\necho \"$name $*\" >> '${temp.resolve("calls")}'\n$script\n")
        file.toFile().setExecutable(true)
    }

    private fun start(vararg args: String, env: Map<String, String> = emptyMap(), before: List<String> = emptyList()): Running {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val launcher = System.getProperty("dawr.bin") + if (windows) ".bat" else ""
        val output = Files.createTempFile(temp, "run", ".txt")
        val process = ProcessBuilder(before + launcher + args)
            .apply {
                environment()["DAWR_HOME"] = home.toString()
                environment()["JAVA_HOME"] = System.getProperty("java.home")
                environment()["PATH"] = "$tools${File.pathSeparator}${System.getenv("PATH")}"
                // A killed `dawr` leaves the library of SQLite and the output of its tools there.
                environment()["JAVA_OPTS"] = "-Djava.io.tmpdir=$temp"
                environment() += env
            }
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start()
        return Running(process, output)
    }

    @Test
    fun `the app in a terminal needs a terminal`() {
        val (code, output) = start("ui", env = agentVariables.associateWith { "" }).finish()

        assertEquals(64, code, output)
        assertContains(output, "`dawr ui` needs a terminal that it can draw in.")
    }

    @Test
    fun `the launcher runs on its own Java, whatever JAVA_HOME says`() {
        val old = Files.createDirectories(temp.resolve("old/bin"))
        fake(old, "java", "exit 99")

        val (code, output) = start("list", env = mapOf("JAVA_HOME" to "${old.parent}", "PATH" to "$tools${File.pathSeparator}$old${File.pathSeparator}/usr/bin:/bin")).finish()

        assertEquals(0, code, output)
    }

    private fun sql(statement: String) = DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db ->
        db.createStatement().use { it.execute(statement) }
    }

    private class Running(private val process: Process, private val output: Path) {
        val running get() = process.isAlive

        /** The launcher replaces itself with Java, so this stops `dawr` itself. */
        fun kill() {
            process.destroyForcibly().waitFor()
        }

        /** SIGTERM. */
        fun ask() = process.destroy()

        fun finish(input: String = ""): Pair<Int, String> {
            process.outputStream.use { it.write(input.toByteArray()) }
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                fail("dawr did not exit. It printed: ${output.readText()}")
            }
            return process.exitValue() to output.readText()
        }
    }

    @Test
    fun `status works twice on a home that did not exist`() {
        val first = start("status").finish()
        val second = start("status").finish()

        assertEquals(0, first.first, first.second)
        assertEquals(first, second)
        assertEquals(5, Regex("(?m)^ {2}none$").findAll(first.second).count())
        assertTrue(home.resolve("ledger.db").exists())
    }

    @Test
    fun `parallel first runs all succeed`() {
        val runs = List(8) { start("status", "--json") }.map { it.finish() }

        assertEquals(setOf(0), runs.map { it.first }.toSet(), runs.joinToString("\n") { it.second })
        assertEquals(1, runs.map { it.second }.toSet().size)
    }

    @Test
    fun `the version is the one of the build, and asking for it makes no ledger`() {
        assertEquals(0 to "dawr ${System.getProperty("dawr.version")}\n", start("--version").finish())
        assertFalse(home.exists())
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    fun `every command works in a folder that was deleted, except exec`() {
        val gone = temp.resolve("gone")
        assertEquals(0, start("add", "desktop:mac", "--kind", "desktop", "--name", "Mac").finish().first)

        // A new zsh does not know the path of such a folder and passes a dot on.
        for (start in listOf("exec", "exec /usr/bin/env PWD=.")) {
            val fromThere = listOf("/bin/sh", "-c", "mkdir '$gone' && cd '$gone' && rmdir '$gone' && $start \"$0\" \"$@\"")
            val (code, claimed) = start("claim", "--device", "desktop:mac", "--owner", "a", before = fromThere).finish()
            assertEquals(0, code, claimed)
            val key = checkNotNull(Regex("lease: (\\S+)").find(claimed)).groupValues[1]
            val refused = start("exec", key, "--", "touch", "here", before = fromThere).finish()
            assertEquals(126, refused.first, refused.second)
            assertContains(refused.second, "The folder that this command runs in was deleted, or you may not read it. Change to another folder first.")
            assertEquals(0, start("release", key, before = fromThere).finish().first)
            assertEquals(0, start("guard", before = fromThere).finish("""{"tool_name":"Bash","tool_input":{"command":"ls"}}""").first)
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    fun `exec works in a folder that exists, whatever the environment says about it`() {
        assertEquals(0, start("add", "desktop:mac", "--kind", "desktop", "--name", "Mac").finish().first)
        val key = checkNotNull(Regex("lease: (\\S+)").find(start("claim", "--device", "desktop:mac", "--owner", "a").finish().second)).groupValues[1]

        listOf("DAWR_FOLDER_GONE=1", "PWD=.", "PWD=/no/such/folder").forEach {
            val (code, output) = start("exec", key, "--", "true", before = listOf("/usr/bin/env", it)).finish()
            assertEquals(0, code, "$it: $output")
        }
    }

    @Test
    fun `usage errors reach the shell as 64`() {
        assertEquals(64, start("nope").finish().first)
    }

    @Test
    fun `names keep their characters in a plain C locale`() {
        start("status").finish()
        sql("INSERT INTO devices(id, kind, native_id, name, state, last_seen) VALUES ('ios:1', 'ios_real', '1', 'Sam\u2019s iPhone', 'online', 1)")

        val (code, output) = start("status", "--json", env = mapOf("LC_ALL" to "C")).finish()

        assertEquals(0, code)
        assertContains(output, "Sam\u2019s iPhone")
    }

    @Test
    fun `the guard prints its answer without the log of the SQLite driver`() {
        // The driver deletes old libraries when it starts, and it cannot delete a folder that is not empty.
        val version = Class.forName("org.sqlite.SQLiteJDBCLoader").getMethod("getVersion").invoke(null)
        val libraries = Files.createDirectory(temp.resolve("libraries"))
        Files.createDirectories(libraries.resolve("sqlite-$version-old/file"))
        start("status").finish()

        val guard = start("guard", env = mapOf("JAVA_OPTS" to "-Dorg.sqlite.tmpdir=$libraries"))
        val (code, output) = guard.finish(input = """{"session_id":"s","cwd":"/","tool_name":"Bash","tool_input":{"command":"adb install a.apk"}}""")

        assertEquals(2, code)
        assertEquals(1, output.trim().lines().size, output)
        assertContains(output, "No lease for `adb install a.apk`")
    }

    @Test
    fun `a SQLite library that cannot be unpacked gives one line`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        val locked = Files.createDirectory(temp.resolve("locked"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("r-x------")))

        val (code, output) = start("status", env = mapOf("JAVA_OPTS" to "-Djava.io.tmpdir=$locked")).finish()

        assertEquals(1, code)
        assertEquals(1, output.trim().lines().size, output)
        assertContains(output, "dawr: ")
        assertContains(output, "$locked")
    }

    @Test
    fun `list finds devices through the tools on PATH, once each, and tracks the ones that leave`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        val simulator = "AAAAAAAA-0000-4000-8000-000000000001"
        val phoneFields = "device usb:1-1 product:o1s model:SM_G991B device:o1s transport_id:2"
        val android = { phone: String ->
            """
            case "$*" in
              "devices -l") printf 'List of devices attached\n%s\n%s\n' 'emulator-5554 device transport_id:1' '$phone' ;;
              "-s emulator-5554 emu avd name") printf 'Pixel_7\r\nOK\r\n' ;;
              "-s PHONE0001 shell "*) printf 'SM-G991B\n14\n34\nPHONE0001\nqcom\n\n\n' ;;
              "-s emulator-5554 shell "*) printf 'sdk\n16\n36\nX\nranchu\nPixel_7\n\n' ;;
              *) exit 1 ;;
            esac
            """.trimIndent()
        }
        fake(tools, "adb", android("PHONE0001 $phoneFields"))
        fake(tools, "emulator", "printf 'Pixel_7\nTablet\n'")
        fake(
            tools, "xcrun",
            """
            case "$*" in
              "--find "*) exit 0 ;;
              "simctl list devices -j") echo '{"devices":{"com.apple.CoreSimulator.SimRuntime.iOS-27-3":[{"udid":"$simulator","isAvailable":true,"state":"Booted","name":"iPhone 17 Pro"}]}}' ;;
              "devicectl list devices --json-output "*) echo '{"result":{"devices":[{"visibilityClass":"simulators","hardwareProperties":{"udid":"$simulator","platform":"iOS","reality":"simulated"}}]}}' > "$5" ;;
              *) exit 1 ;;
            esac
            """.trimIndent(),
        )

        val (code, first) = start("list").finish()
        fake(tools, "adb", android(""))
        val second = start("list").finish().second

        assertEquals(0, code, first)
        assertEquals(
            """
            ID                                        NAME           OS          STATE     LEASE  HOLDER  WAITING
            android:PHONE0001                         SM-G991B       Android 14  online    -      -       -
            android:avd:Pixel_7                       Pixel_7        Android 16  online    -      -       -
            android:avd:Tablet                        Tablet         -           shutdown  -      -       -
            ios:$simulator  iPhone 17 Pro  iOS 27.3    online    -      -       -

            """.trimIndent(),
            first,
        )
        assertContains(second, Regex("android:PHONE0001 .* offline "))
        val readOnly = Regex(
            "adb devices -l|adb -s \\S+ emu avd name|adb -s \\S+ shell getprop [a-z._]+(; getprop [a-z._]+)*|emulator -list-avds|" +
                "xcrun --find \\w+|xcrun simctl list devices -j|xcrun devicectl list devices --json-output \\S+",
        )
        assertEquals(emptyList(), temp.resolve("calls").readLines().filterNot(readOnly::matches))
    }

    @Test
    fun `lists that run at once share their looks for devices`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        fake(tools, "adb", "sleep 1; echo 'List of devices attached'")

        val runs = List(8) { start("list") }.map { it.finish() }

        assertEquals(setOf(0), runs.map { it.first }.toSet(), runs.joinToString("\n") { it.second })
        val looks = temp.resolve("calls").readLines().count { it == "adb devices -l" }
        assertTrue(looks < 8, "$looks looks")
    }

    @Test
    fun `a look that is asked to stop takes its tools with it and claims nothing`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()
        assertEquals(0, start("list").finish().first)
        fake(tools, "emulator", "sleep 50 & echo $! > '$temp/child'; echo $$ > '$temp/tool'; wait")
        val claim = start("claim")
        val pids = files("child", "tool")
        assertTrue(pids.all(::runs))

        claim.ask()

        assertEquals(143 to "", claim.finish())
        assertEquals(emptyList(), pids.filter(::runs))
        assertEquals(emptyList(), temp.listDirectoryEntries("dawr*.tmp"))
        assertContains(start("status").finish().second, "Leases\n  none")
    }

    private fun onePhone() = fake(
        tools, "adb",
        """
        case "$*" in
          "devices -l") printf 'List of devices attached\nPHONE0001 device usb:1-1\n' ;;
          "-s PHONE0001 shell "*) printf 'SM-G991B\n14\n34\nPHONE0001\nqcom\n\n\n' ;;
          *) exit 1 ;;
        esac
        """.trimIndent(),
    )

    @Test
    fun `ten claims at once give one lease and nine busy answers`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()

        repeat(3) { round ->
            val runs = List(10) { start("claim", "--platform", "android", "--owner", "agent$it") }.map { it.finish() }

            assertEquals(mapOf(0 to 1, 3 to 9), runs.groupingBy { it.first }.eachCount(), "round $round\n" + runs.joinToString("\n") { it.second })
            val key = runs.single { it.first == 0 }.second.lines().single { it.startsWith("lease: ") }.removePrefix("lease: ")
            assertEquals(8, start("release", key.substringBefore('-')).finish().first)
            assertEquals(0, start("release", key).finish().first)
        }
    }

    @Test
    fun `an idle lease ends and the device can be claimed again`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()

        assertEquals(0, start("claim", env = mapOf("DAWR_IDLE_SECS" to "600")).finish().first)
        assertEquals(3, start("claim").finish().first)
        sql("UPDATE leases SET last_activity = last_activity - 600")

        assertEquals(0, start("claim").finish().first)
        assertContains(start("status").finish().second, "idle_expired")
    }

    @Test
    fun `queued claims get one device in order`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()
        var held = value("lease", start("claim").finish())
        val waits = List(3) { value("ticket", start("claim", "--queue", "--owner", "agent$it").finish()) }.map { start("wait", "--ticket", it) }

        waits.forEachIndexed { index, wait ->
            assertEquals(0, start("release", held).finish().first)
            held = value("lease", wait.finish())
            assertEquals(waits.size - index - 1, waits.count { it.running })
        }
    }

    @Test
    fun `claims that wait at once share one device without a clash`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()

        val waiting = List(4) { start("claim", "--wait") }.toMutableList()
        while (waiting.isNotEmpty()) {
            val done = waiting.waitForOne()
            assertEquals(waiting.size - 1, waiting.count { it.running })
            waiting -= done
            assertEquals(0, start("release", value("lease", done.finish())).finish().first)
        }
    }

    @Test
    fun `a killed wait loses its ticket after two minutes`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()
        start("claim").finish()
        val ticket = value("ticket", start("claim", "--queue").finish())
        val wait = start("wait", "--ticket", ticket)
        untilTicketIsSeen()
        wait.kill()

        sql("UPDATE tickets SET waiter_seen = waiter_seen - 100")
        assertContains(start("status").finish().second, Regex("Queue\n +ID"))
        sql("UPDATE tickets SET waiter_seen = waiter_seen - 30")

        assertContains(start("status").finish().second, "Queue\n  none")
        assertEquals(7, start("wait", "--ticket", ticket).finish().first)
    }

    private fun untilTicketIsSeen() {
        val deadline = System.nanoTime() + 20_000_000_000
        DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db ->
            db.createStatement().use { statement ->
                while (!statement.executeQuery("SELECT 1 FROM tickets WHERE waiter_seen IS NOT NULL").use { it.next() }) {
                    if (System.nanoTime() < deadline) Thread.sleep(20) else fail("nobody waits")
                }
            }
        }
    }

    private fun files(vararg names: String) = names.map { name ->
        val file = temp.resolve(name)
        val deadline = System.nanoTime() + 20_000_000_000
        while (!file.exists() || !file.readText().endsWith("\n")) if (System.nanoTime() < deadline) Thread.sleep(20) else fail("no $name")
        file.readText().trim()
    }

    /** Java also counts a process that has ended and waits for its parent to notice. */
    private fun runs(pid: String): Boolean {
        val state = ProcessBuilder("ps", "-o", "stat=", "-p", pid).start().inputReader().readText().trim()
        return state.isNotEmpty() && !state.startsWith("Z")
    }

    @Test
    fun `a command that runs longer than the idle time keeps its lease`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()
        val lease = value("lease", start("claim").finish())
        val run = start("exec", lease, "--", "sh", "-c", "echo started > '$temp/started'; while [ ! -e '$temp/stop' ]; do sleep 0.1; done; echo from the command; exit 3")
        files("started")
        sql("UPDATE leases SET idle_secs = 1")

        Thread.sleep(1_500)
        assertContains(start("status").finish().second, " running\n")
        sql("UPDATE leases SET last_activity = 1")
        assertEquals(3, start("claim").finish().first)
        temp.resolve("stop").writeText("")

        assertEquals(3 to "from the command\n", run.finish())
        Thread.sleep(1_100)
        assertEquals(0, start("claim").finish().first)
    }

    @Test
    fun `input, output and open files pass through`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()
        val lease = value("lease", start("claim").finish())
        temp.resolve("extra").writeText("from a file\n")
        val script = temp.resolve("script").also { it.writeText("exec 9< '$temp/extra'\necho from input | '${System.getProperty("dawr.bin")}' exec $lease -- sh -c 'cat; cat <&9'\n") }

        val shell = ProcessBuilder("sh", "$script").redirectErrorStream(true)
            .apply { environment() += mapOf("DAWR_HOME" to "$home", "JAVA_HOME" to System.getProperty("java.home"), "PATH" to "$tools:${System.getenv("PATH")}") }.start()

        assertEquals("from input\nfrom a file\n", shell.inputReader().readText())
        assertEquals(0, shell.waitFor())
    }

    /** zsh takes a bare `{device} >` as the name of a file handle. */
    @Test
    fun `the placeholder that a claim prints works in zsh before a redirect`() {
        val zsh = listOf("/bin/zsh", "/usr/bin/zsh").firstOrNull { Files.isExecutable(Path.of(it)) }
        assumeTrue(zsh != null)
        onePhone()
        val claim = start("claim").finish()
        val placeholder = Regex("\\((\\S+) expands to").find(claim.second)!!.groupValues[1]
        val line = "'${System.getProperty("dawr.bin")}' exec ${value("lease", claim)} -- echo $placeholder > '$temp/named'"

        val shell = ProcessBuilder(zsh, "-f", "-c", line).redirectErrorStream(true)
            .apply { environment() += mapOf("DAWR_HOME" to "$home", "JAVA_HOME" to System.getProperty("java.home"), "PATH" to "$tools:${System.getenv("PATH")}") }.start()

        assertEquals("" to 0, shell.inputReader().readText() to shell.waitFor())
        assertEquals("PHONE0001\n", temp.resolve("named").readText())
    }

    @Test
    fun `exec for another phone installs nothing`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()
        val lease = value("lease", start("claim").finish())
        sql("INSERT INTO devices(id, kind, native_id, name, state, last_seen) VALUES ('android:OTHER', 'android_real', 'OTHER', 'Other', 'online', 1)")

        assertEquals(64, start("exec", lease, "--", "adb", "-s", "OTHER", "install", "app.apk").finish().first)
        assertEquals(8, start("exec", "1-wrong234", "--", "adb", "install", "app.apk").finish().first)
        assertEquals(0, temp.resolve("calls").readLines().count { "install" in it })
        start("exec", lease, "--", "adb", "-s", "{device}", "install", "app.apk").finish()
        assertEquals(listOf("adb -s PHONE0001 install app.apk"), temp.resolve("calls").readLines().filter { "install" in it })
    }

    @Test
    fun `a command whose dawr exec was killed is stopped before the device is granted again`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()
        val lease = value("lease", start("claim").finish())
        // In its own process group, as `timeout` starts its command.
        val moved = "setpgrp(0, 0); open F, q(>), shift; print F qq(\$\$\\n); close F; sleep 50"
        val run = start("exec", lease, "--", "sh", "-c", "sleep 50 & echo $! > '$temp/child'; perl -e '$moved' '$temp/moved' & echo $$ > '$temp/command'; wait")
        val pids = files("child", "moved", "command")

        run.kill()
        assertTrue(pids.all(::runs))
        sql("UPDATE leases SET last_activity = last_activity - 1800")

        assertEquals("2", value("lease", start("claim").finish()).substringBefore('-'))
        assertTrue(pids.none(::runs))
    }

    @Test
    fun `a dawr exec that is asked to stop takes its command with it`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()
        val lease = value("lease", start("claim").finish())
        val run = start("exec", lease, "--", "sh", "-c", "echo $$ > '$temp/command'; sleep 50")
        val pid = files("command").single()

        run.ask()

        assertEquals(143, run.finish().first)
        assertTrue(!runs(pid))
        assertContains(start("status").finish().second, Regex("exec_ended .* its `dawr exec` died \\(\\d+s\\) .*\n"))
    }

    @Test
    fun `a dawr exec that is asked to stop while its command starts leaves nothing behind`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        onePhone()
        val lease = value("lease", start("claim").finish())

        // Its first step asks `dawr exec` to stop, which is earlier than any other process could.
        val runs = List(6) { start("exec", lease, "--", "sh", "-c", "echo $$ > '$temp/early$it'; kill -TERM \$PPID; sleep 50") }
        val pids = runs.indices.flatMap { files("early$it") }

        assertEquals(List(6) { 143 }, runs.map { it.finish().first })
        assertEquals(emptyList(), pids.filter(::runs))
    }

    /** Its emulator writes its pid when it starts. */
    private fun oneShutDownAvd() {
        fake(tools, "emulator", "[ \"$1\" = -list-avds ] && echo Pixel_7 && exit; echo running $2; echo $$ > '$temp/pid'; exec sleep 50")
        fake(
            tools, "adb",
            """
            [ -e '$temp/pid' ] || { [ "$*" = 'devices -l' ] && echo 'List of devices attached' && exit; exit 1; }
            case "$*" in
              "devices -l") printf 'List of devices attached\nemulator-5554 device transport_id:1\n' ;;
              "-s emulator-5554 emu avd name") printf 'Pixel_7\r\nOK\r\n' ;;
              "-s emulator-5554 shell getprop sys.boot_completed") echo 1 ;;
              "-s emulator-5554 shell getprop "*) printf 'sdk\n16\n36\nX\nranchu\nPixel_7\n\n' ;;
              *) exit 1 ;;
            esac
            """.trimIndent(),
        )
    }

    @Test
    fun `claim, boot and exec work on an AVD that was shut down`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        oneShutDownAvd()
        val lease = value("lease", start("claim").finish())
        assertEquals(4, start("exec", lease, "--", "true").finish().first)

        val boot = start("boot", lease)
        val pid = files("pid").single()
        try {
            assertContains(boot.finish().second, "ready: android:avd:Pixel_7 (emulator-5554, Android 16)\n")

            assertEquals(0 to "emulator-5554\n", start("exec", lease, "--", "sh", "-c", "echo \$ANDROID_SERIAL").finish())
            assertTrue(runs(pid))
            assertEquals("running Pixel_7", home.resolve("boot-Pixel_7.log").readText().trim())
        } finally {
            ProcessHandle.of(pid.toLong()).ifPresent { it.destroy() }
        }
    }

    @Test
    fun `a second boot waits for the emulator that is still starting`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        oneShutDownAvd()
        home.createDirectories().resolve("boot-Pixel_7.pid").writeText("damaged")
        // It runs before adb lists it.
        fake(tools, "emulator", "[ \"$1\" = -list-avds ] && echo Pixel_7 && exit; echo $$ > '$temp/starting'; exec sleep 50")
        val lease = value("lease", start("claim").finish())
        assertEquals(5, start("boot", lease, "--timeout", "1s").finish().first)
        val pid = files("starting").single()
        try {
            val second = start("boot", lease)
            Thread.sleep(1_500)
            temp.resolve("pid").writeText("$pid\n")

            assertEquals(0, second.finish().first)
            assertEquals(1, temp.resolve("calls").readLines().count { it == "emulator -avd Pixel_7" })
        } finally {
            ProcessHandle.of(pid.toLong()).ifPresent { it.destroy() }
        }
    }

    @Test
    fun `an emulator that a script under exec has booted stays when the script ends`() {
        assumeTrue("posix" in temp.fileSystem.supportedFileAttributeViews())
        oneShutDownAvd()
        start("add", "computer", "--kind", "desktop", "--name", "Computer").finish()
        val computer = value("lease", start("claim", "--platform", "desktop").finish())
        val avd = value("lease", start("claim", "--platform", "android").finish())

        val script = start("exec", computer, "--", System.getProperty("dawr.bin"), "boot", avd)
        val pid = files("pid").single()
        try {
            assertEquals(0, script.finish().first)
            Thread.sleep(500)
            assertTrue(runs(pid))
        } finally {
            ProcessHandle.of(pid.toLong()).ifPresent { it.destroy() }
        }
    }

    private fun value(name: String, run: Pair<Int, String>): String {
        assertEquals(0, run.first, run.second)
        return run.second.lines().first { it.startsWith("$name: ") }.removePrefix("$name: ")
    }

    private fun List<Running>.waitForOne(): Running {
        val deadline = System.nanoTime() + 30_000_000_000
        while (System.nanoTime() < deadline) firstOrNull { !it.running }?.let { return it } ?: Thread.sleep(50)
        fail("no claim got the device")
    }
}
