package dawr.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dawr.core.Board
import dawr.core.Event
import dawr.core.Ticket
import dawr.core.duration
import dawr.desk.Action
import dawr.desk.DeskState
import dawr.desk.Section
import dawr.desk.describe
import dawr.desk.personWaitsFor
import dawr.desk.sections
import dawr.desk.summary
import dawr.desk.typeText
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun DeskScreen(state: DeskState, onAction: (Action) -> Unit, layout: PanelLayout = remember { PanelLayout() }, menu: @Composable () -> Unit = {}) {
    val board = state.board
    Column(Modifier.fillMaxSize().background(colors.background).padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Dawr", color = colors.ink, style = Type.title)
            Text(board?.summary().orEmpty(), Modifier.weight(1f), colors.muted, style = Type.body)
            if (board != null) SmallButton(if (layout.shown) "Hide queue and events" else "Show queue and events") { layout.shown = !layout.shown }
            menu()
        }
        state.problem?.let { Notice("Cannot read the ledger: $it. Dawr tries again every few seconds.", colors.warning) }
        if (state.warnings.isNotEmpty()) {
            Column(Modifier.heightIn(max = 90.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
                state.warnings.forEach { Notice(it, colors.muted) }
            }
        }
        if (board == null) return@Column
        Panels(
            layout,
            Modifier.weight(1f),
            devices = { if (board.cards.isEmpty()) NoDevices() else Cards(board, state, onAction) },
            queue = { Panel("Queue") { Queue(board, state.now, onAction) } },
            events = { Panel("Events") { Events(board) } },
        )
    }
}

@Composable
private fun Notice(text: String, color: Color) {
    val shape = RoundedCornerShape(8.dp)
    Text(text, Modifier.fillMaxWidth().border(1.dp, color, shape).padding(horizontal = 12.dp, vertical = 8.dp), color, style = Type.small, maxLines = 3, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun NoDevices() = Box(Modifier.fillMaxSize(), Alignment.Center) {
    Text("No devices yet. Connect a phone with USB debugging, or create an emulator or a simulator.", color = colors.muted, style = Type.body)
}

@Composable
private fun Cards(board: Board, state: DeskState, onAction: (Action) -> Unit) {
    LazyVerticalGrid(GridCells.Adaptive(320.dp), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        board.sections().forEach { section ->
            item(section.title, span = { GridItemSpan(maxLineSpan) }) { SectionTitle(section) }
            items(section.cards, key = { it.device.id }) { DeviceCard(it, state.now, board.personWaitsFor(it), it.device.id in state.claiming, onAction) }
        }
    }
}

@Composable
private fun SectionTitle(section: Section) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(section.title, Modifier.semantics { heading() }, colors.ink, style = Type.heading)
    Text(section.summary(), color = colors.muted, style = Type.small)
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Column(Modifier.fillMaxSize().background(colors.surface, shape).border(1.dp, colors.line, shape).padding(14.dp), Arrangement.spacedBy(8.dp)) {
        Text(title, color = colors.ink, style = Type.heading)
        content()
    }
}

@Composable
private fun Queue(board: Board, now: Long, onAction: (Action) -> Unit) {
    if (board.queue.isEmpty()) return Text("Nobody waits for a device.", color = colors.muted, style = Type.body)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(board.queue, key = { it.id }) { TicketRow(board, it, now, onAction) }
    }
}

@Composable
private fun TicketRow(board: Board, ticket: Ticket, now: Long, onAction: (Action) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val ofPerson = ticket.ownerKind == "human"
            Text(if (ofPerson) "You" else ticket.owner, color = if (ofPerson) colors.person else colors.ink, style = Type.strong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${board.describe(ticket.wants)}, waiting ${duration(now - ticket.createdAt)}", color = colors.muted, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (ticket != board.queue.first()) SmallButton("Front") { onAction(Action.Front(ticket.id)) }
        SmallButton("Cancel") { onAction(Action.Cancel(ticket.id)) }
    }
}

private val clockTime = DateTimeFormatter.ofPattern("HH:mm:ss")

@Composable
private fun Events(board: Board) {
    if (board.events.isEmpty()) return Text("Nothing has happened yet.", color = colors.muted, style = Type.body)
    val names = board.cards.associate { it.device.id to it.device.name }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) { items(board.events) { EventRow(it, names[it.deviceId]) } }
}

@Composable
private fun EventRow(event: Event, device: String?) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(clockTime.format(Instant.ofEpochSecond(event.ts).atZone(ZoneId.systemDefault())), color = colors.muted, style = Type.code)
        Text(event.typeText(), Modifier.width(110.dp), colors.ink, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(device, event.owner, event.detail).joinToString("  "), color = colors.muted, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
