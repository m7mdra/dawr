package dawr.app

import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.TimeUnit
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.getPosixFilePermissions
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs the `dawr` command in the runtime that the packaged app gets. */
@DisabledOnOs(OS.WINDOWS)
class BundledCliTest {
    @TempDir
    lateinit var temp: Path

    private val runtime = Path(System.getProperty("dawr.runtime"))

    private fun run(command: Path, vararg args: String, input: String = "", env: Map<String, String> = emptyMap(), folder: Path = temp): Triple<Int, String, String> {
        val files = listOf("in", "out", "err").map(temp::resolve)
        files[0].writeBytes(input.toByteArray())
        val builder = ProcessBuilder(listOf("$command") + args).directory(folder.toFile())
            .redirectInput(files[0].toFile()).redirectOutput(files[1].toFile()).redirectError(files[2].toFile())
        // Nothing on this machine helps the command: no Java, no tools and no variables.
        builder.environment().apply {
            clear()
            putAll(mapOf("DAWR_HOME" to "${temp.resolve("home")}", "JAVA_HOME" to "/broken", "PATH" to "") + env)
        }
        val process = builder.start()
        val ended = process.waitFor(30, TimeUnit.SECONDS)
        if (!ended) process.destroyForcibly()
        assertTrue(ended, "no end")
        return Triple(process.exitValue(), files[1].readText(), files[2].readText())
    }

    private val empty = """{"devices":[],"leases":[],"queue":[],"requests":[],"events":[]}""" + "\n"

    @Test
    fun `the command works through links, without Java or tools on the machine`() {
        val command = runtime.resolve("cli/bin/dawr")
        val folder = temp.resolve("my tools").createDirectories()
        val absolute = folder.resolve("dawr").createSymbolicLinkPointingTo(command)
        val relative = temp.resolve("dawr").createSymbolicLinkPointingTo(Path("my tools/dawr"))

        listOf(command, absolute, relative).forEach { assertEquals(Triple(0, empty, ""), run(it, "status", "--json")) }
        assertEquals(Triple(0, "dawr ${System.getProperty("dawr.version")}\n", ""), run(command, "--version"))

        val hook = """{"tool_name":"Bash","tool_input":{"command":"adb install app.apk"}}"""
        assertEquals(2, run(relative, "guard", input = hook).first)
        assertContains(run(relative, "hook-config").second, "\"command\": \"${command.toRealPath()}\"")
    }

    @Test
    fun `the app holds its license and the notices of the software in it`() {
        val folder = runtime.resolve("legal/dawr")

        assertContains(folder.resolve("LICENSE").readText(), "Apache License")
        val notices = folder.resolve("THIRD_PARTY_NOTICES.txt").readText()
        listOf("Colormath", "SQLite JDBC", "Skia").forEach { assertContains(notices, "\n$it\n") }
    }

    @Test
    fun `the command works when it is called by a relative path`() {
        val sh = Path("/bin/sh")
        temp.resolve("dawr").createSymbolicLinkPointingTo(temp.toRealPath().relativize(runtime.resolve("cli/bin/dawr").toRealPath()))

        assertEquals(Triple(0, empty, ""), run(sh, "dawr", "status", "--json"))
        // With this variable, `cd` looks for a relative folder somewhere else.
        assertEquals(Triple(0, empty, ""), run(sh, "cli/bin/dawr", "status", "--json", env = mapOf("CDPATH" to "$temp"), folder = runtime))
    }

    @Test
    fun `the command works in a folder that was deleted`() {
        val gone = temp.resolve("gone")
        // A new zsh does not know the path of such a folder and passes a dot on.
        for (start in listOf("exec", "exec /usr/bin/env PWD=.")) {
            val there = "/bin/mkdir '$gone' && cd '$gone' && /bin/rmdir '$gone' && $start \"$0\" \"$@\""
            val (code, output) = run(Path("/bin/sh"), "-c", there, "${runtime.resolve("cli/bin/dawr")}", "status", "--json")

            assertEquals(0 to empty, code to output, start)
        }
    }

    @Test
    fun `a cache that does not fit is never mentioned`() {
        val copy = temp.resolve("copy")
        runtime.toFile().copyRecursively(copy.toFile())
        listOf("bin/java", "cli/bin/dawr", "lib/jspawnhelper").map(copy::resolve).filter { it.exists() }.forEach { it.toFile().setExecutable(true) }
        val cache = copy.resolve("cli/lib/dawr.aot")
        val good = cache.readBytes()

        for (percent in listOf(0, 20, 40, 60, 80, 97)) {
            val start = good.size / 100 * percent
            cache.writeBytes(good.copyOf().also { it.fill(0x55, start, start + 4_096) })
            assertEquals(Triple(0, empty, ""), run(copy.resolve("cli/bin/dawr"), "status", "--json"), "damaged at $start")
        }
        cache.writeBytes(good.copyOf(100_000))
        assertEquals(Triple(0, empty, ""), run(copy.resolve("cli/bin/dawr"), "status", "--json"))
        cache.deleteExisting()
        assertEquals(Triple(0, empty, ""), run(copy.resolve("cli/bin/dawr"), "status", "--json"))
    }

    @Test
    fun `the jars hold no native libraries, and SQLite lies next to them`() {
        val lib = runtime.resolve("cli/lib").listDirectoryEntries()

        val natives = lib.filter { it.toString().endsWith(".jar") }.flatMap { jar ->
            java.util.zip.ZipFile(jar.toFile()).use { zip -> zip.entries().asSequence().map { it.name }.filter { Regex(".*\\.(dylib|jnilib|so|dll|a)").matches(it) }.toList() }
        }
        assertEquals(emptyList(), natives)
        assertEquals(1, lib.count { "sqlitejdbc" in it.fileName.toString() })
    }

    @Test
    fun `every user of the machine can run the command`() = listOf("bin/java", "cli/bin/dawr").forEach {
        assertContains(runtime.resolve(it).getPosixFilePermissions(), PosixFilePermission.OTHERS_EXECUTE, it)
    }
}
