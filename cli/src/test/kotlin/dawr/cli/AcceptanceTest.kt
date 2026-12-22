package dawr.cli

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.sql.DriverManager
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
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

    private fun start(vararg args: String, env: Map<String, String> = emptyMap()): Running {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val launcher = System.getProperty("dawr.bin") + if (windows) ".bat" else ""
        val output = Files.createTempFile(temp, "run", ".txt")
        val process = ProcessBuilder(launcher, *args)
            .apply {
                environment()["DAWR_HOME"] = home.toString()
                environment()["JAVA_HOME"] = System.getProperty("java.home")
                environment()["PATH"] = "$tools${File.pathSeparator}${System.getenv("PATH")}"
                environment() += env
            }
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start()
        return Running(process, output)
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

        fun finish(): Pair<Int, String> {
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
        assertEquals(4, Regex("(?m)^ {2}none$").findAll(first.second).count())
        assertTrue(home.resolve("ledger.db").exists())
    }

    @Test
    fun `parallel first runs all succeed`() {
        val runs = List(8) { start("status", "--json") }.map { it.finish() }

        assertEquals(setOf(0), runs.map { it.first }.toSet(), runs.joinToString("\n") { it.second })
        assertEquals(1, runs.map { it.second }.toSet().size)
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
            ID                                        NAME           OS          STATE     LEASE  HOLDER
            android:PHONE0001                         SM-G991B       Android 14  online    -      -
            android:avd:Pixel_7                       Pixel_7        Android 16  online    -      -
            android:avd:Tablet                        Tablet         -           shutdown  -      -
            ios:$simulator  iPhone 17 Pro  iOS 27.3    online    -      -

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
        Thread.sleep(2_000)
        wait.kill()

        sql("UPDATE tickets SET waiter_seen = waiter_seen - 100")
        assertContains(start("status").finish().second, Regex("Queue\n +ID"))
        sql("UPDATE tickets SET waiter_seen = waiter_seen - 30")

        assertContains(start("status").finish().second, "Queue\n  none")
        assertEquals(7, start("wait", "--ticket", ticket).finish().first)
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
