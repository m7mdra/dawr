package dawr.desk

import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.readSymbolicLink
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@DisabledOnOs(OS.WINDOWS)
class CommandLinkTest {
    @TempDir
    lateinit var temp: Path

    private val first get() = temp.resolve("first")
    private val second get() = temp.resolve("second")

    private fun command(runtime: String = "Dawr's app/runtime"): Path =
        temp.resolve(runtime).resolve("cli/bin/dawr").also { it.createParentDirectories().writeText("#!/bin/sh\n") }

    private fun link(command: Path = command()) = CommandLink(command, listOf(first, second))

    @Test
    fun `the command goes to the first folder that exists`() {
        second.createDirectories()

        assertEquals(CommandLink.Result.Installed(second.resolve("dawr")), link().install())

        assertEquals(command(), second.resolve("dawr").readSymbolicLink())
    }

    @Test
    fun `a folder without write access is passed over`() {
        listOf(first, second).forEach { it.createDirectories() }
        first.toFile().setWritable(false)
        try {
            assertEquals(CommandLink.Result.Installed(second.resolve("dawr")), link().install())
        } finally {
            first.toFile().setWritable(true)
        }
    }

    @Test
    fun `without a folder it says what to run`() {
        val quoted = "'${temp.toString().replace("'", "'\\''")}/Dawr'\\''s app/runtime/cli/bin/dawr'"

        assertEquals(CommandLink.Result.NeedsAdmin("sudo mkdir -p '$first' && sudo ln -sfn $quoted '$first/dawr'"), link().install())
    }

    @Test
    fun `a link to another place is replaced where it is, and a file is not`() {
        listOf(first, second).forEach { it.createDirectories() }
        val old = command("old")
        second.resolve("dawr").createSymbolicLinkPointingTo(old)
        old.deleteExisting()

        assertEquals(CommandLink.Result.Installed(second.resolve("dawr")), link().install())
        assertEquals(command(), second.resolve("dawr").readSymbolicLink())

        second.resolve("dawr").deleteExisting()
        first.resolve("dawr").writeText("mine")
        assertEquals(CommandLink.Result.InTheWay(first.resolve("dawr")), link().install())
        assertEquals("mine", first.resolve("dawr").readText())
    }

    @Test
    fun `only an installed app has a command to link`() {
        val runtime = command().parent.parent.parent

        assertNotNull(commandLink(runtime, "Mac OS X", temp))
        assertNotNull(commandLink(runtime, "Linux", temp))
        assertNull(commandLink(runtime, "Windows 11", temp))
        assertNull(commandLink(temp, "Mac OS X", temp))
        assertNull(commandLink(command("AppTranslocation/1/d/Dawr.app").parent.parent.parent, "Mac OS X", temp))
    }

    @Test
    fun `an app in a place that goes away does not open at login`() {
        listOf("/Volumes/Dawr/Dawr.app/Contents/MacOS/Dawr", "/private/var/folders/x/AppTranslocation/1/d/Dawr.app/Contents/MacOS/Dawr").forEach {
            assertNull(loginItem(it, "Mac OS X", emptyMap(), temp))
        }
    }
}
