package dawr.app

import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import dawr.core.DawrHome

fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "Dawr") {
        BasicText("Ledger: ${DawrHome.resolve().ledgerFile}")
    }
}
