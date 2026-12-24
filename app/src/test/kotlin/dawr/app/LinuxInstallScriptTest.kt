package dawr.app

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.io.path.Path
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The packages are real and hold only a small script with the answers of `dawr`. `apt-get` unpacks them into the test folder. */
@EnabledOnOs(OS.LINUX)
class LinuxInstallScriptTest {
    @TempDir
    lateinit var temp: Path

    private val root get() = temp.resolve("root").createDirectories()
    private val app get() = root.resolve("opt/dawr")
    private val files get() = temp.resolve("files").createDirectories()
    private val calls get() = temp.resolve("calls")
    private val opened get() = temp.resolve("opened")
    private val running = mutableListOf<Process>()

    @AfterEach
    fun stop() = running.forEach { it.destroyForcibly() }

    private fun script(path: Path, text: String) {
        path.parent.createDirectories()
        path.writeText("#!/bin/sh\n$text\n")
        path.toFile().setExecutable(true)
    }

    private fun app(at: Path, name: String, leases: String = "", starts: Boolean = true, settings: String = "same") {
        at.createDirectories().resolve("name").writeText(name)
        script(at.resolve("bin/Dawr"), "echo $name >> '$opened'")
        script(
            at.resolve("lib/runtime/cli/bin/dawr"),
            """
            case "${'$'}1" in
              status) echo '{"devices":[],"leases":[$leases],"queue":[]}'; exit ${if (starts) 0 else 1} ;;
              hook-config) echo "$settings" ;;
            esac
            """.trimIndent(),
        )
    }

    private fun release(version: String, starts: Boolean = true, settings: String = "same") {
        val folder = temp.resolve("build $version")
        app(folder.resolve("opt/dawr"), version, starts = starts, settings = settings)
        folder.resolve("DEBIAN").createDirectories().resolve("control")
            .writeText("Package: dawr\nVersion: $version\nArchitecture: amd64\nMaintainer: Unknown <unknown@example.org>\nDescription: Dawr\n")
        val deb = files.resolve("dawr_${version}_amd64.deb")
        assertEquals(0, ProcessBuilder("dpkg-deb", "--root-owner-group", "--build", "$folder", "$deb").redirectErrorStream(true).start().also { it.inputReader().readText() }.waitFor())
        val sum = MessageDigest.getInstance("SHA-256").digest(deb.readBytes()).joinToString("") { "%02x".format(it) }
        files.resolve("SHA256SUMS").writeText("$sum  ${deb.name}\n")
    }

    /** [password] is what happens while `sudo` asks for it the first time. */
    private fun install(vararg args: String, cpu: String = "amd64", installs: Boolean = true, user: Int = 1000, password: String = ":", env: Map<String, String> = emptyMap()): Pair<Int, String> {
        val tools = temp.resolve("tools")
        val asked = temp.resolve("asked").apply { deleteIfExists() }
        script(tools.resolve("dpkg"), "echo $cpu")
        script(tools.resolve("id"), "echo $user")
        script(tools.resolve("sudo"), "[ -e '$asked' ] || { touch '$asked'; $password; } || exit 1; \"\$@\"")
        script(tools.resolve("apt-get"), "echo \"\$*\" >> '$calls'; for file; do :; done; ${if (installs) "dpkg-deb -x \"\$file\" '$root'" else "exit 100"}")
        val whole = Path("../scripts/install.sh").readText()
        val here = temp.resolve("install.sh").apply { writeText(whole.replace("app=/opt/dawr ", "app='$app' ")) }
        assertContains(here.readText(), "app='$app' ")
        val work = temp.resolve("work").createDirectories()
        val process = ProcessBuilder(listOf("sh", "$here") + args).redirectErrorStream(true)
            .apply { environment() += mapOf("PATH" to "$tools:/usr/bin:/bin", "TMPDIR" to "$work") + env }.start()
        val output = process.inputReader().readText()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        assertEquals(emptyList(), work.listDirectoryEntries())
        return process.exitValue() to output
    }

    private fun installed() = app.resolve("name").takeIf { it.exists() }?.readText()

    @Test
    fun `the package is installed and updated with apt`() {
        release("1.0.0")
        val (code, output) = install("--from", "$files")
        assertEquals(0, code, output)
        assertEquals("1.0.0", installed())
        assertContains(output, "Dawr 1.0.0 is in $app.")
        assertContains(output, "Install the dawr command")
        assertContains(calls.readText(), Regex("install -y --reinstall --allow-downgrades /.*/dawr_1\\.0\\.0_amd64\\.deb"))

        release("1.0.1", settings = "other")
        assertContains(install("--from", "$files").second, "The settings of the guard have changed.")
        assertEquals("1.0.1", installed())
        assertFalse(opened.exists())
    }

    @Test
    fun `an open app quits and opens again`() {
        app(app, "old")
        // The system names the program of a process, so it has to be a real one.
        val program = app.resolve("bin/Dawr").apply { deleteIfExists() }
        Path("/bin/bash").toRealPath().copyTo(program).toFile().setExecutable(true)
        val window = ProcessBuilder("$program", "-c", "read line").start().also(running::add)
        val other = ProcessBuilder("sleep", "60").start().also(running::add)
        Thread.sleep(300)
        assertTrue(window.isAlive)
        release("2.0.0")

        val (code, output) = install("--from", "$files")

        assertEquals(0, code, output)
        assertTrue(window.waitFor(5, TimeUnit.SECONDS))
        assertTrue(other.isAlive)
        val deadline = System.nanoTime() + 5_000_000_000
        while (!opened.exists() && System.nanoTime() < deadline) Thread.sleep(20)
        assertEquals("2.0.0\n", opened.readText())
    }

    @Test
    fun `nothing changes while a device is in use, or with a package that is wrong`() {
        app(app, "old", leases = "{}")
        release("2.0.0")
        assertContains(install("--from", "$files").second, "error: a device is in use")

        app(app, "old")
        assertContains(install("--from", "$files", "--version", "3.0.0").second, "error: there is no dawr_3.0.0_amd64.deb")
        assertContains(install("--from", "$files", "--to", "$temp").second, "error: --to is for Macs.")
        assertContains(install("--from", "$files", cpu = "arm64").second, "error: the package needs an x86-64 processor.")
        files.resolve("SHA256SUMS").writeText("${"0".repeat(64)}  dawr_2.0.0_amd64.deb\n")
        assertContains(install("--from", "$files").second, "does not match its checksum")
        release("2.0.0", starts = false)
        assertContains(install("--from", "$files").second, "error: the new app does not start.")

        assertFalse(calls.exists())
        assertEquals("old", installed())
    }

    @Test
    fun `a device that is claimed while sudo asks for the password counts`() {
        app(app, "old")
        app(temp.resolve("later"), "old", leases = "{}")
        release("2.0.0")
        val (code, output) = install("--from", "$files", password = "cp -R '$temp/later/.' '$app'")
        assertEquals(1, code)
        assertContains(output, "error: a device is in use")
        assertContains(install("--from", "$files", password = "false").second, "error: the package needs the rights of an administrator.")
        assertFalse(calls.exists())
        assertEquals("old", installed())
    }

    @Test
    fun `with sudo the script would look at the devices of root`() {
        release("2.0.0")
        assertContains(install("--from", "$files", user = 0, env = mapOf("SUDO_USER" to "somebody")).second, "error: run this without sudo.")
        assertFalse(calls.exists())
        assertEquals(0, install("--from", "$files", user = 0, password = "false").first)
        assertEquals("2.0.0", installed())
    }

    @Test
    fun `an answer of apt that is no is told`() {
        app(app, "old")
        release("2.0.0")
        val (code, output) = install("--from", "$files", installs = false)
        assertEquals(1, code)
        assertContains(output, "error: the package was not installed.")
        assertEquals("old", installed())
    }
}
