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
import dawr.desk.CommandLink
import dawr.desk.Option
import dawr.desk.Updates
import dawr.desk.commandLink
import dawr.desk.loginItem
import dawr.desk.options

/** Null stands for an app that is not installed. */
@Composable
fun OptionsMenu(loginItem: LoginItem?, commandLink: CommandLink?, updates: Updates, copy: (String) -> Unit, say: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(emptyList<Option>()) }
    Box {
        SmallButton("Options") {
            options = options(loginItem, commandLink, updates, hand = { copy(it); "in the clipboard" }, say)
            open = true
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { option ->
                DropdownMenuItem({ Text(option.text, style = Type.body) }, enabled = option.enabled, onClick = { open = false; option.choose() })
            }
        }
    }
}
