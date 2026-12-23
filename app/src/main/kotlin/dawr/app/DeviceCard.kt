package dawr.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dawr.core.Card
import dawr.core.DeviceState
import dawr.core.Lease
import dawr.core.Request

private val lengths = listOf("Until I release it" to null, "For 30 minutes" to 1_800L, "For 1 hour" to 3_600L, "For 2 hours" to 7_200L, "For 4 hours" to 14_400L)

/** A free device needs less room. [waiting] is true when the person has a ticket for this device, [claiming] while a claim of theirs runs. */
@Composable
fun DeviceCard(card: Card, now: Long, waiting: Boolean, claiming: Boolean, onAction: (Action) -> Unit) {
    val lease = card.lease
    val shape = RoundedCornerShape(10.dp)
    Column(
        Modifier.fillMaxWidth().height(if (lease == null) 112.dp else 178.dp).background(if (lease?.ofPerson == true) colors.personSurface else colors.surface, shape)
            .border(1.dp, colors.line, shape).padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlatformIcon(card.device.kind.platform)
            Text(card.device.name, Modifier.weight(1f), colors.ink, style = Type.heading, maxLines = 1, overflow = TextOverflow.Ellipsis)
            StateLamp(card)
        }
        Text(card.device.describe(), color = colors.muted, style = Type.small, maxLines = 1)
        Spacer(Modifier.height(10.dp))
        if (lease != null) Holder(card, lease, now)
        Spacer(Modifier.weight(1f))
        Actions(card, waiting, claiming, onAction)
    }
}

@Composable
private fun StateLamp(card: Card) {
    val color = stateColor(card)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(card.stateText(), color = color, style = Type.small)
    }
}

@Composable
private fun stateColor(card: Card): Color = when {
    card.lease?.ofPerson == true -> colors.person
    card.lease != null -> colors.agent
    card.isFree -> colors.free
    else -> colors.muted
}

@Composable
private fun Holder(card: Card, lease: Lease, now: Long) {
    if (!lease.ofPerson) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(lease.owner, color = colors.ink, style = Type.strong, maxLines = 1)
            lease.purpose?.let { Text(it, color = colors.muted, style = Type.body, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
    val long = card.runsLong(now)
    Text(card.timeText(now) + if (long) ", longer than usual" else "", color = if (long) colors.warning else colors.muted, style = Type.small)
    val online = card.device.state == DeviceState.ONLINE
    if (!online) {
        Text("The device is ${card.device.state.id}.", color = if (card.device.state == DeviceState.SHUTDOWN) colors.muted else colors.warning, style = Type.small)
    }
    card.request?.takeIf { lease.ofPerson }?.let {
        Text("${it.owner} asks: ${it.reason}", color = colors.ink, style = Type.body, maxLines = if (online) 3 else 2, overflow = TextOverflow.Ellipsis)
    }
    card.lastCommand?.let { Text(it, color = colors.ink, style = Type.code, maxLines = if (online) 2 else 1, overflow = TextOverflow.Ellipsis) }
}

@Composable
private fun Actions(card: Card, waiting: Boolean, claiming: Boolean, onAction: (Action) -> Unit) {
    val device = card.device
    val lease = card.lease
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        when {
            lease == null && device.state == DeviceState.OUT_OF_SERVICE -> SmallButton("Restore") { onAction(Action.Restore(device.id)) }
            lease == null -> {
                if (claiming) Text("Claiming", color = colors.person, style = Type.small) else if (card.isFree) ClaimButton { onAction(Action.Claim(device.id, it)) }
                SmallButton("Out of service") { onAction(Action.OutOfService(device.id)) }
            }
            card.request != null && lease.ofPerson -> {
                SmallButton("Give it back", colors.free) { onAction(Action.Release(lease.id)) }
                DeclineButton(card, checkNotNull(card.request)) { onAction(Action.Decline(lease.id, it)) }
            }
            lease.ofPerson -> SmallButton("Release") { onAction(Action.Release(lease.id)) }
            else -> {
                if (waiting) Text("You wait for it", color = colors.person, style = Type.small) else SmallButton("Queue") { onAction(Action.Queue(device.id)) }
                if (!lease.ending) SmallButton("Release") { onAction(Action.Release(lease.id)) }
                StopButton("Revoke", card, lease) { onAction(Action.Revoke(lease.id, it)) }
                StopButton("Take over", card, lease) { onAction(Action.TakeOver(lease.id, it)) }
            }
        }
    }
}

@Composable
private fun ClaimButton(onClaim: (Long?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        SmallButton("Claim", colors.free) { open = true }
        DropdownMenu(open, { open = false }) {
            lengths.forEach { (text, secs) ->
                DropdownMenuItem({ Text(text, style = Type.body) }, { open = false; onClaim(secs) }, Modifier.height(32.dp))
            }
        }
    }
}

@Composable
private fun DeclineButton(card: Card, request: Request, onConfirm: (String) -> Unit) {
    var asking by remember(request) { mutableStateOf(false) }
    SmallButton("Decline") { asking = true }
    if (!asking) return
    val text = "${request.owner} asks: ${request.reason}"
    ReasonDialog("Keep ${card.device.name}?", text, "Decline", "Message, which the agent sees", required = true, { asking = false }) { message ->
        asking = false
        message?.let(onConfirm)
    }
}

@Composable
private fun StopButton(text: String, card: Card, lease: Lease, onConfirm: (String?) -> Unit) {
    // The question is about this lease. The next one on the device starts without it.
    var asking by remember(lease.id) { mutableStateOf(false) }
    SmallButton(text, colors.warning) { asking = true }
    if (!asking) return
    val command = if (card.runningSince != null) " It stops the command that ${lease.owner} runs now." else ""
    val outcome = if (text == "Revoke") "This ends lease ${lease.id}." else "This ends lease ${lease.id} and gives ${card.device.name} to you, before anyone who waits."
    ReasonDialog("$text ${card.device.name}?", outcome + command, text, "Reason, which the agent sees", required = false, { asking = false }) { reason ->
        asking = false
        onConfirm(reason)
    }
}
