package dawr.cli

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.sql.DriverManager
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs the installed launcher as its own process. */
class AcceptanceTest {
    @TempDir
    lateinit var temp: Path

    private val home get() = temp.resolve("home")

    private fun start(vararg args: String, env: Map<String, String> = emptyMap()): Process {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val launcher = System.getProperty("dawr.bin") + if (windows) ".bat" else ""
        return ProcessBuilder(launcher, *args)
            .apply {
                environment()["DAWR_HOME"] = home.toString()
                environment()["JAVA_HOME"] = System.getProperty("java.home")
                environment() += env
            }
            .redirectErrorStream(true)
            .start()
    }

    private fun Process.finish(): Pair<Int, String> {
        val output = inputStream.bufferedReader().readText()
        check(waitFor(30, TimeUnit.SECONDS)) { "dawr did not exit" }
        return exitValue() to output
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
        DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db ->
            db.createStatement().use {
                it.execute("INSERT INTO devices(id, kind, native_id, name, state, last_seen) VALUES ('ios:1', 'ios_real', '1', 'Sam\u2019s iPhone', 'online', 1)")
            }
        }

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
}
