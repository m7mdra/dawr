package dawr.app

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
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

private const val CLI = "Contents/runtime/Contents/Home/cli/bin/dawr"

/** The apps here hold only a small script with the answers of `dawr`. */
@EnabledOnOs(OS.MAC, architectures = ["aarch64"])
class InstallScriptTest {
    @TempDir
    lateinit var temp: Path

    private val apps get() = temp.resolve("my apps").createDirectories()
    private val app get() = apps.resolve("Dawr.app")
    private val files get() = temp.resolve("files").createDirectories()
    private val opened get() = temp.resolve("opened")
    private val running = mutableListOf<Process>()

    @AfterEach
    fun stop() = running.forEach { it.destroyForcibly() }

    private fun script(path: Path, text: String) {
        path.parent.createDirectories()
        path.writeText("#!/bin/sh\n$text\n")
        path.toFile().setExecutable(true)
    }

    private fun app(at: Path, name: String, leases: String = "", starts: Boolean = true, guard: Int = 0, settings: String = "same") {
        at.resolve("Contents").createDirectories().resolve("name").writeText(name)
        script(
            at.resolve(CLI),
            """
            case "${'$'}1" in
              status) echo '{"devices":[],"leases":[$leases],"queue":[]}'; exit ${if (starts) 0 else 1} ;;
              guard) exit $guard ;;
              hook-config) echo "$settings" ;;
            esac
            """.trimIndent(),
        )
    }

    private fun release(version: String, starts: Boolean = true, guard: Int = 0, settings: String = "same") {
        val folder = temp.resolve("build $version").createDirectories()
        app(folder.resolve("Dawr.app"), version, starts = starts, guard = guard, settings = settings)
        val zip = files.resolve("Dawr-$version-macos-arm64.zip")
        assertEquals(0, ProcessBuilder("ditto", "-c", "-k", "--keepParent", "$folder/Dawr.app", "$zip").start().waitFor())
        val sum = MessageDigest.getInstance("SHA-256").digest(zip.readBytes()).joinToString("") { "%02x".format(it) }
        files.resolve("SHA256SUMS").writeText("$sum  ${zip.name}\n")
    }

    /** [newest] is where GitHub forwards to. */
    private fun install(vararg args: String, newest: String = "releases"): Pair<Int, String> {
        val tools = temp.resolve("tools")
        script(tools.resolve("open"), "echo \"\$*\" >> '$opened'")
        script(
            tools.resolve("curl"),
            """
            case "${'$'}*" in
              *"/m7mdra/dawr/releases/latest") echo "https://github.com/m7mdra/dawr/$newest" ;;
              *"/m7mdra/dawr/releases/download/v"*) for url; do :; done; name="${'$'}{url##*/}"
                 case "${'$'}url" in *"/v${newest.substringAfterLast("/v")}/${'$'}name") cp "$files/${'$'}name" "${'$'}4" ;; *) exit 22 ;; esac ;;
              *) exit 6 ;;
            esac
            """.trimIndent(),
        )
        val work = temp.resolve("work").createDirectories()
        val process = ProcessBuilder(listOf("sh", "${Path("../scripts/install.sh").toAbsolutePath()}", "--to", "$apps") + args)
            .redirectErrorStream(true).apply { environment() += mapOf("PATH" to "$tools:/usr/bin:/bin:/usr/sbin:/sbin", "TMPDIR" to "$work") }.start()
        val output = process.inputReader().readText()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        assertEquals(emptyList(), work.listDirectoryEntries())
        assertTrue(apps.listDirectoryEntries().all { it.name == "Dawr.app" }, "$apps")
        return process.exitValue() to output
    }

    private fun installed() = app.resolve("Contents/name").takeIf { it.exists() }?.readText()

    @Test
    fun `the same command installs the newest release and updates it`() {
        release("1.9.0")
        val (first, help) = install(newest = "releases/tag/v1.9.0")
        assertEquals(0, first, help)
        assertEquals("1.9.0", installed())
        assertContains(help, "Install the dawr command")

        release("1.10.0")
        val (second, output) = install(newest = "releases/tag/v1.10.0")
        assertEquals(0, second, output)
        assertEquals("1.10.0", installed())
        assertEquals("Getting Dawr 1.10.0\nDawr 1.10.0 is in $apps.\n", output)
        assertFalse(opened.exists())
    }

    @Test
    fun `a certain release and files from a folder`() {
        release("1.9.0")
        release("1.10.0")
        assertEquals(0, install("--from", "$files").first)
        assertEquals("1.10.0", installed())

        release("1.9.0")
        assertEquals(0, install("--from", "$files", "--version", "v1.9.0").first)
        assertEquals("1.9.0", installed())
    }

    @Test
    fun `without a release, an answer or the right file nothing changes`() {
        app(app, "old")
        fun fails(reason: String, vararg args: String, newest: String = "releases/tag/v2.0.0") {
            val (code, output) = install(*args, newest = newest)
            assertEquals(1, code, output)
            assertContains(output, "error: $reason")
            assertEquals("old", installed())
        }
        fails("there is no release of Dawr yet", newest = "releases")
        fails("could not download SHA256SUMS of version 2.0.0")
        release("1.0.0")
        fails("could not download Dawr-2.0.0-macos-arm64.zip of version 2.0.0")
        fails("there is no Dawr-3.0.0-macos-arm64.zip", "--from", "$files", "--version", "3.0.0")
        files.resolve("SHA256SUMS").writeText("${"0".repeat(64)}  Dawr-1.0.0-macos-arm64.zip\n")
        fails("Dawr-1.0.0-macos-arm64.zip does not match its checksum", "--from", "$files")
        files.resolve("SHA256SUMS").writeText("")
        fails("the release has no checksum for Dawr-1.0.0-macos-arm64.zip", "--from", "$files")
        fails("unknown option --gui", "--gui")
        fails("--from needs a value", "--from")
    }

    @Test
    fun `an app that does not work never replaces the old one`() {
        app(app, "old")
        release("2.0.0", starts = false)
        assertContains(install("--from", "$files").second, "error: the new app does not start")
        assertEquals("old", installed())

        release("2.0.0", guard = 1)
        assertContains(install("--from", "$files").second, "error: the new app does not work in $apps")
        assertEquals("old", installed())
    }

    @Test
    fun `nothing changes while a device is in use`() {
        app(app, "old", leases = """{"id":1}""")
        release("2.0.0")

        val (code, output) = install("--from", "$files")

        assertEquals(1, code)
        assertContains(output, "a device is in use")
        assertEquals("old", installed())
    }

    @Test
    fun `an open app quits and opens again`() {
        app(app, "old")
        release("2.0.0", settings = "other")
        val window = ProcessBuilder("bash", "-c", "exec -a \"\$0\" sleep 60", "$app/Contents/MacOS/Dawr").start().also(running::add)
        Thread.sleep(300)

        val (code, output) = install("--from", "$files")

        assertEquals(0, code, output)
        assertTrue(window.waitFor(5, TimeUnit.SECONDS))
        assertEquals("-g $app\n", opened.readText())
        assertEquals("2.0.0", installed())
        assertContains(output, "The settings of the guard have changed.")
    }

    @Test
    fun `a broken app and the rest of a run that was cut off are cleared up`() {
        release("2.0.0")
        app(app, "broken", starts = false)
        app(apps.resolve(".Dawr-old.app"), "older")
        assertEquals(0, install("--from", "$files").first)
        assertEquals("2.0.0", installed())

        app.toFile().renameTo(apps.resolve(".Dawr-old.app").toFile())
        assertEquals(1, install("--from", "$files", "--version", "9.0.0").first)
        assertEquals("2.0.0", installed())
    }
}
