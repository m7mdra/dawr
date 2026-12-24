package dawr.app

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dawr.core.LoginItem

/** What an installed app can set up on this machine. Null stands for an app that is not installed. */
@Composable
fun OptionsMenu(loginItem: LoginItem?, commandLink: CommandLink?, updates: Updates?, copy: (String) -> Unit, say: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var atLogin by remember { mutableStateOf(loginItem?.isEnabled() ?: false) }
    var looks by remember { mutableStateOf(updates?.isEnabled() ?: false) }

    @Composable
    fun Entry(text: String, enabled: Boolean, action: () -> Unit) = DropdownMenuItem(
        text = { Text(if (enabled) text else "$text (installed app only)", style = Type.body) },
        enabled = enabled,
        onClick = {
            open = false
            runCatching(action).onFailure { say("That did not work: ${it.message}") }
        },
    )

    Box {
        SmallButton("Options") { open = true }
        DropdownMenu(open, { open = false }) {
            Entry(if (atLogin) "Do not open at login" else "Open at login", loginItem != null) {
                loginItem?.setEnabled(!atLogin)
                atLogin = loginItem?.isEnabled() ?: false
            }
            Entry("Install the dawr command", commandLink != null) {
                val result = commandLink?.install() ?: return@Entry
                if (result is CommandLink.Result.NeedsAdmin) copy(result.command)
                say(result.message())
            }
            Entry(if (looks) "Do not look for updates" else "Look for updates", updates != null) {
                updates?.setEnabled(!looks)
                looks = updates?.isEnabled() ?: false
            }
        }
    }
}

private fun CommandLink.Result.message() = when (this) {
    is CommandLink.Result.Installed -> "dawr is in ${link.parent}. Agents and new terminals can use it."
    is CommandLink.Result.InTheWay -> "$link is a file that Dawr did not make. Remove it first."
    is CommandLink.Result.NeedsAdmin -> "Dawr may not write to that folder. The command for your terminal is in the clipboard."
}
