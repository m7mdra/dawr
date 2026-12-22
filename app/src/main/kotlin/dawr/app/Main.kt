package dawr.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import dawr.core.DawrHome
import dawr.core.LoginItem
import dawr.core.discovery.deviceProviders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.Dimension
import java.awt.desktop.AppReopenedListener
import java.time.Clock
import java.util.logging.Level
import java.util.logging.Logger

private val driverLog = Logger.getLogger("org.sqlite")

fun main(args: Array<String>) {
    // The driver logs stack traces for errors that the window shows.
    driverLog.level = Level.OFF
    val desk = Desk(DawrHome.resolve(), deviceProviders(), Clock.systemDefaultZone(), System.getProperty("user.name"))
    application { App(desk, loginItem(), startHidden = BACKGROUND in args) }
}

@Composable
private fun ApplicationScope.App(desk: Desk, loginItem: LoginItem?, startHidden: Boolean) {
    val state by desk.state.collectAsState()
    val scope = rememberCoroutineScope()
    val tray = rememberTrayState()
    val window = rememberWindowState(size = DpSize(1080.dp, 800.dp))
    // Without a tray nothing could open the window again.
    var open by remember { mutableStateOf(!startHidden || !isTraySupported) }
    var shown by remember { mutableIntStateOf(0) }
    fun show() {
        open = true
        window.isMinimized = false
        shown++
    }

    LaunchedEffect(desk) { desk.run { open && !window.isMinimized } }
    LaunchedEffect(desk) { for (device in desk.grants) tray.sendNotification(Notification("${device.name} is yours", "Release it in Dawr when you are done.")) }
    LaunchedEffect(Unit) { onDockClick(::show) }

    if (isTraySupported) {
        val waiting = state.board?.queue.orEmpty().size
        Tray(remember(waiting) { TrayIcon(waiting) }, tray, tooltip = "Dawr: ${state.board?.summary() ?: "no ledger"}", onAction = ::show) {
            Item("Show Dawr", onClick = ::show)
            Item("Quit", onClick = ::exitApplication)
        }
    }
    Window({ if (isTraySupported) open = false else exitApplication() }, window, visible = open, title = "Dawr") {
        LaunchedEffect(Unit) { this@Window.window.minimumSize = Dimension(640, 560) }
        LaunchedEffect(shown) { if (shown > 0) this@Window.window.toFront() }
        val messages = remember { SnackbarHostState() }
        LaunchedEffect(desk) { for (refusal in desk.refusals) messages.showSnackbar(refusal) }
        DeskTheme {
            Box(Modifier.fillMaxSize()) {
                DeskScreen(state, { action -> scope.launch(Dispatchers.IO) { desk.perform(action) } }) { LoginMenu(loginItem) { messages.showSnackbar(it) } }
                SnackbarHost(messages, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

/** On macOS a click on the icon in the Dock opens a closed window. */
private fun onDockClick(show: () -> Unit) {
    if (!Desktop.isDesktopSupported()) return
    val desktop = Desktop.getDesktop()
    if (desktop.isSupported(Desktop.Action.APP_EVENT_REOPENED)) desktop.addAppEventListener(AppReopenedListener { show() })
}

@Composable
private fun LoginMenu(item: LoginItem?, onFailure: suspend (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(item?.isEnabled() ?: false) }
    Box {
        SmallButton("Options") { open = true }
        DropdownMenu(open, { open = false }) {
            val text = if (item == null) "Open at login (installed app only)" else if (enabled) "Do not open at login" else "Open at login"
            DropdownMenuItem({ Text(text, style = Type.body) }, enabled = item != null, onClick = {
                open = false
                runCatching { item?.setEnabled(!enabled) }.onFailure { scope.launch { onFailure("Cannot change this: ${it.message}") } }
                enabled = item?.isEnabled() ?: false
            })
        }
    }
}
