@file:OptIn(ExperimentalTestApi::class)

package dawr.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dawr.core.DawrHome
import dawr.core.LoginItem
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

@DisabledOnOs(OS.WINDOWS)
class OptionsMenuTest {
    @TempDir
    lateinit var temp: Path

    private val copied = mutableListOf<String>()
    private val said = mutableListOf<String>()

    private class Login(private var enabled: Boolean = false, private val broken: Boolean = false) : LoginItem {
        override fun isEnabled() = enabled
        override fun setEnabled(enabled: Boolean) = if (broken) error("disk full") else this.enabled = enabled
    }

    private fun choose(vararg texts: String, login: LoginItem? = Login(), link: CommandLink? = null, updates: Updates? = null) = runComposeUiTest {
        setContent { DeskTheme { OptionsMenu(login, link, updates, copied::add, said::add) } }
        texts.forEach {
            onNodeWithText("Options").performClick()
            onNodeWithText(it).performClick()
        }
    }

    @Test
    fun `installing the command says where it is or what to do`() {
        val folder = temp.resolve("bin").createDirectories()
        val link = CommandLink(temp.resolve("dawr"), listOf(folder))

        choose("Install the dawr command", link = link)
        folder.resolve("dawr").deleteExisting()
        folder.resolve("dawr").writeText("mine")
        choose("Install the dawr command", link = link)
        choose("Install the dawr command", link = CommandLink(temp.resolve("dawr"), listOf(temp.resolve("none"))))

        assertEquals(
            listOf(
                "dawr is in $folder. Agents and new terminals can use it.",
                "$folder/dawr is a file that Dawr did not make. Remove it first.",
                "Dawr may not write to that folder. The command for your terminal is in the clipboard.",
            ),
            said,
        )
        assertEquals(listOf("sudo mkdir -p '$temp/none' && sudo ln -sfn '$temp/dawr' '$temp/none/dawr'"), copied)
    }

    @Test
    fun `opening at login goes on and off, and a failure is shown`() {
        val login = Login()
        choose("Open at login", login = login)
        assertEquals(true, login.isEnabled())
        choose("Do not open at login", "Open at login", "Do not open at login", login = login)
        assertEquals(false, login.isEnabled())

        choose("Open at login", login = Login(broken = true))
        assertEquals(listOf("That did not work: disk full"), said)
    }

    @Test
    fun `looking for updates goes off and on`() {
        val updates = Updates("1.0", DawrHome(temp.resolve("home")))
        choose("Do not look for updates", updates = updates)
        assertEquals(false, updates.isEnabled())
        choose("Look for updates", "Do not look for updates", "Look for updates", updates = updates)
        assertEquals(true, updates.isEnabled())
    }

    @Test
    fun `an app that is not installed offers none of them`() = runComposeUiTest {
        setContent { DeskTheme { OptionsMenu(null, null, null, {}, {}) } }
        onNodeWithText("Options").performClick()
        listOf("Open at login", "Install the dawr command", "Look for updates").map { "$it (installed app only)" }.forEach { onNodeWithText(it).assertIsNotEnabled() }
    }
}
