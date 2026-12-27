package dawr.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import dawr.core.DawrHome
import dawr.core.LoginItem
import dawr.core.dawrVersion
import dawr.core.discovery.deviceProviders
import dawr.desk.Action
import dawr.desk.BACKGROUND
import dawr.desk.CommandLink
import dawr.desk.Desk
import dawr.desk.Updates
import dawr.desk.commandLink
import dawr.desk.loginItem
import dawr.desk.notice
import dawr.desk.summary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.Dimension
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.desktop.AppReopenedListener
import java.net.URI
import java.time.Clock
import kotlin.system.exitProcess

private val onMac = System.getProperty("os.name").startsWith("Mac")

fun main(args: Array<String>) {
    // Lets macOS color the icon in its menu bar.
    System.setProperty("apple.awt.enableTemplateImages", "true")
    val home = DawrHome.resolve()
    val desk = Desk(home, deviceProviders(), Clock.systemDefaultZone(), System.getProperty("user.name"))
    val updates = Updates(dawrVersion, home)
    application { App(desk, loginItem(), commandLink(), updates, startHidden = BACKGROUND in args) }
}

@Composable
private fun ApplicationScope.App(desk: Desk, loginItem: LoginItem?, commandLink: CommandLink?, updates: Updates, startHidden: Boolean) {
    val state by desk.state.collectAsState()
    val release = updates.release.collectAsState().value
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
    LaunchedEffect(desk) { tray.announce(desk.news) }
    LaunchedEffect(updates) { updates.run() }
    LaunchedEffect(Unit) { onDockClick(::show) }
    fun perform(action: Action) = scope.launch(Dispatchers.IO) { desk.perform(action) }

    if (isTraySupported) {
        val waiting = state.board?.queue.orEmpty().size
        Tray(remember(waiting) { TrayIcon(waiting, template = onMac) }, tray, tooltip = "Dawr: ${state.board?.summary() ?: "no ledger"}", onAction = ::show) {
            Item("Show Dawr", onClick = ::show)
            if (release != null) Item(release.notice()) { openPage(release.page) }
            Item("Quit", onClick = ::quit)
        }
    }
    RequestWindow(state.board) { perform(it) }
    Window({ if (isTraySupported) open = false else quit() }, window, visible = open, title = "Dawr") {
        LaunchedEffect(Unit) { this@Window.window.minimumSize = Dimension(640, 560) }
        LaunchedEffect(shown) { if (shown > 0) this@Window.window.toFront() }
        val messages = remember { SnackbarHostState() }
        LaunchedEffect(desk) { for (refusal in desk.refusals) messages.showSnackbar(refusal) }
        DeskTheme {
            Box(Modifier.fillMaxSize()) {
                DeskScreen(state, { perform(it) }) {
                    if (release != null) UpdateButton(release, ::openPage)
                    OptionsMenu(loginItem, commandLink, updates, ::copyToClipboard) { scope.launch { messages.showSnackbar(it) } }
                }
                Messages(messages, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

/** Ends at once. `exitApplication` would wait for a tool or a request that hangs. */
private fun quit(): Unit = exitProcess(0)

/** On macOS a click on the icon in the Dock opens a closed window. */
private fun onDockClick(show: () -> Unit) {
    if (!Desktop.isDesktopSupported()) return
    val desktop = Desktop.getDesktop()
    if (desktop.isSupported(Desktop.Action.APP_EVENT_REOPENED)) desktop.addAppEventListener(AppReopenedListener { show() })
}

/** Some Linux desktops cannot open a page for a program. Then the address is in the clipboard. */
private fun openPage(address: String) {
    runCatching { Desktop.getDesktop().browse(URI(address)) }.onFailure { copyToClipboard(address) }
}

private fun copyToClipboard(text: String) = Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
