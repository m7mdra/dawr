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
import androidx.compose.runtime.key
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
import dawr.desk.Action
import dawr.desk.CardAction
import dawr.desk.Question
import dawr.desk.actions
import dawr.desk.claimLengths
import dawr.desk.describe
import dawr.desk.isFree
import dawr.desk.perform
import dawr.desk.question
import dawr.desk.runsLong
import dawr.desk.stateText
import dawr.desk.timeText
import dawr.desk.underWay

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
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        card.underWay(waiting, claiming)?.let { Text(it, color = colors.person, style = Type.small) }
        card.actions(waiting, claiming).forEach { action ->
            key(action) {
                val color = when (action) {
                    CardAction.CLAIM, CardAction.GIVE_BACK -> colors.free
                    CardAction.REVOKE, CardAction.TAKE_OVER -> colors.warning
                    else -> colors.ink
                }
                val question = card.question(action)
                when {
                    action == CardAction.CLAIM -> ClaimButton(color) { onAction(card.perform(action, lengthSecs = it)) }
                    question != null -> AskingButton(action, card, question, color) { onAction(card.perform(action, it)) }
                    else -> SmallButton(action.label, color) { onAction(card.perform(action)) }
                }
            }
        }
    }
}

@Composable
private fun ClaimButton(color: Color, onClaim: (Long?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        SmallButton(CardAction.CLAIM.label, color) { open = true }
        DropdownMenu(open, { open = false }) {
            claimLengths.forEach { (text, secs) ->
                DropdownMenuItem({ Text(text, style = Type.body) }, { open = false; onClaim(secs) }, Modifier.height(32.dp))
            }
        }
    }
}

@Composable
private fun AskingButton(action: CardAction, card: Card, question: Question, color: Color, onConfirm: (String?) -> Unit) {
    // The question is about this lease or this request. The next one starts without it.
    var asking by remember(card.lease?.id, card.request?.ticketId.takeIf { action == CardAction.DECLINE }) { mutableStateOf(false) }
    SmallButton(action.label, color) { asking = true }
    if (!asking) return
    ReasonDialog(question.title, question.text, action.label, question.field, question.required, { asking = false }) { answer ->
        asking = false
        if (answer != null || !question.required) onConfirm(answer)
    }
}
