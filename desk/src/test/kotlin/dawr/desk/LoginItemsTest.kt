package dawr.desk

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoginItemsTest {
    @TempDir
    lateinit var home: Path

    private fun check(system: String, app: String, file: String, line: String, env: Map<String, String> = emptyMap()) {
        val item = assertNotNull(loginItem(app, system, env, home))
        assertFalse(item.isEnabled())

        item.setEnabled(true)

        assertTrue(item.isEnabled())
        assertContains(home.resolve(file).readText(), line)
        assertFalse(assertNotNull(loginItem("/moved/Dawr", system, env, home)).isEnabled())
        item.setEnabled(false)
        assertFalse(home.resolve(file).exists() || item.isEnabled())
        item.setEnabled(false)
    }

    @Test
    fun `each system gets its own file`() {
        check("Mac OS X", "/Apps & more/Dawr.app/Contents/MacOS/Dawr", "Library/LaunchAgents/io.github.m7mdra.dawr.plist", "<string>/Apps &amp; more/Dawr.app</string>")
        check("Linux", "/opt/100%/da\$wr/bin/Dawr", ".config/autostart/io.github.m7mdra.dawr.desktop", "Exec=\"/opt/100%%/da\\\\\$wr/bin/Dawr\" --background\n")
        check("Linux", "/opt/Dawr", "xdg/autostart/io.github.m7mdra.dawr.desktop", "Exec=\"/opt/Dawr\" --background\n", mapOf("XDG_CONFIG_HOME" to "${home.resolve("xdg")}"))
        check("Windows 11", "C:\\Dawr\\Dawr.exe", "roaming/Microsoft/Windows/Start Menu/Programs/Startup/Dawr.cmd", "@chcp 65001 >nul\r\n@start \"\" \"C:\\Dawr\\Dawr.exe\" --background\r\n", mapOf("APPDATA" to "${home.resolve("roaming")}"))
    }

    @Test
    fun `macOS starts the app behind the one in front`() {
        assertNotNull(loginItem("/Applications/Dawr.app/Contents/MacOS/Dawr", "Mac OS X", emptyMap(), home)).setEnabled(true)

        val words = Regex("<string>(.*)</string>").findAll(home.resolve("Library/LaunchAgents/io.github.m7mdra.dawr.plist").readText()).map { it.groupValues[1] }
        assertEquals(listOf("/usr/bin/open", "-g", "-a", "/Applications/Dawr.app", "--args", "--background"), words.drop(1).toList())
    }

    @Test
    fun `a file that cannot be read counts as not enabled`() {
        val item = assertNotNull(loginItem("/opt/Dawr", "Linux", emptyMap(), home))
        home.resolve(".config/autostart/io.github.m7mdra.dawr.desktop").createDirectories()

        assertFalse(item.isEnabled())
    }

    @Test
    fun `only an installed app can open at login`() = assertNull(loginItem(null, "Mac OS X", emptyMap(), home))

    @Test
    fun `the command of an installed app finds its app`() {
        val mac = home.resolve("Dawr.app/Contents")
        val linux = home.resolve("opt/dawr")
        for (program in listOf(mac.resolve("MacOS/Dawr"), linux.resolve("bin/Dawr"))) {
            program.createParentDirectories().createFile().toFile().setExecutable(true)
        }

        assertEquals("$mac/MacOS/Dawr", installedApp(mac.resolve("runtime/Contents/Home")))
        assertEquals("$linux/bin/Dawr", installedApp(linux.resolve("lib/runtime")))
        assertNull(installedApp(home.resolve("jdk")))
    }
}
