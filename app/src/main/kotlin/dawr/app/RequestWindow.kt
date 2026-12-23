package dawr.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.awt.SwingWindow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dawr.core.Board
import dawr.core.Card
import dawr.core.MAX_REQUEST_TEXT
import dawr.core.Request
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Toolkit
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

/** The first device of a person that somebody asks for. [later] holds the tickets whose request the person put off. */
fun Board.asked(later: Set<Long>): Card? = cards.firstOrNull { it.lease?.ofPerson == true && it.request != null && it.request?.ticketId !in later }

/** Opens above all other windows when somebody asks for a device of the person. A notification needs a permission that the person may have missed. */
@Composable
fun RequestWindow(board: Board?, onAction: (Action) -> Unit) {
    var later by remember { mutableStateOf(emptySet<Long>()) }
    val card = board?.asked(later) ?: return
    val request = card.request ?: return
    val putOff = { later = later + request.ticketId }
    key(request.ticketId) {
        SwingWindow(visible = true, create = { requestWindow(request, card, putOff) }, dispose = ComposeWindow::dispose) {
            DeskTheme { RequestPanel(card, request, onAction, putOff) }
        }
    }
}

private fun requestWindow(request: Request, card: Card, onClose: () -> Unit) = ComposeWindow().apply {
    title = "${request.owner} asks for ${card.device.name}"
    isAlwaysOnTop = true
    // The person may be typing somewhere else.
    isAutoRequestFocus = false
    isResizable = false
    setSize(WIDTH, HEIGHT)
    val screen = (MouseInfo.getPointerInfo()?.device ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice).defaultConfiguration
    val taken = Toolkit.getDefaultToolkit().getScreenInsets(screen)
    setLocation(screen.bounds.x + screen.bounds.width - taken.right - WIDTH - MARGIN, screen.bounds.y + taken.top + MARGIN)
    addWindowListener(object : WindowAdapter() {
        override fun windowClosing(event: WindowEvent) = onClose()
    })
}

@Composable
fun RequestPanel(card: Card, request: Request, onAction: (Action) -> Unit, onLater: () -> Unit) {
    var message by remember(request.ticketId) { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(colors.background).padding(16.dp), Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlatformIcon(card.device.kind.platform)
            Text("${request.owner} asks for ${card.device.name}", color = colors.ink, style = Type.heading, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(request.reason, Modifier.weight(1f).verticalScroll(rememberScrollState()), colors.ink, style = Type.body)
        OutlinedTextField(
            message,
            { message = it.take(MAX_REQUEST_TEXT) },
            Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = Type.body,
            label = { Text("Message, needed to decline", style = Type.small) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton("Give it back", colors.free) { onAction(Action.Release(request.leaseId)) }
            SmallButton("Decline", enabled = message.isNotBlank()) { onAction(Action.Decline(request.leaseId, message.trim())) }
            Spacer(Modifier.weight(1f))
            SmallButton("Later", colors.muted, onClick = onLater)
        }
    }
}

private const val WIDTH = 420
private const val HEIGHT = 250
private const val MARGIN = 12
