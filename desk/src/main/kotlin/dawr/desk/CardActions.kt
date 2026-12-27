package dawr.desk

import dawr.core.Board
import dawr.core.Card
import dawr.core.DeviceState
import dawr.core.Lease

/** What a person can do with a card. The [label] is on the button. */
enum class CardAction(val label: String) {
    CLAIM("Claim"),
    OUT_OF_SERVICE("Out of service"),
    RESTORE("Restore"),
    GIVE_BACK("Give it back"),
    DECLINE("Decline"),
    QUEUE("Queue"),
    RELEASE("Release"),
    REVOKE("Revoke"),
    TAKE_OVER("Take over"),
}

/** How long a person can claim a device. */
val claimLengths = listOf("Until I release it" to null, "For 30 minutes" to 1_800L, "For 1 hour" to 3_600L, "For 2 hours" to 7_200L, "For 4 hours" to 14_400L)

/** True when the person has a ticket for this device. */
fun Board.personWaitsFor(card: Card) = queue.any { it.ownerKind == "human" && it.wants.device == card.device.id }

/** What a card offers now. [waiting] is true when the person has a ticket for it, [claiming] while a claim of theirs runs. */
fun Card.actions(waiting: Boolean, claiming: Boolean): List<CardAction> {
    val lease = lease ?: return when {
        device.state == DeviceState.OUT_OF_SERVICE -> listOf(CardAction.RESTORE)
        isFree && !claiming -> listOf(CardAction.CLAIM, CardAction.OUT_OF_SERVICE)
        else -> listOf(CardAction.OUT_OF_SERVICE)
    }
    return when {
        lease.ofPerson && request != null -> listOf(CardAction.GIVE_BACK, CardAction.DECLINE)
        lease.ofPerson -> listOf(CardAction.RELEASE)
        else -> listOfNotNull(CardAction.QUEUE.takeUnless { waiting }, CardAction.RELEASE.takeUnless { lease.ending }, CardAction.REVOKE, CardAction.TAKE_OVER)
    }
}

/** Stands where the button of a thing was that the person has started. */
fun Card.underWay(waiting: Boolean, claiming: Boolean): String? = when {
    lease == null -> "Claiming".takeIf { claiming }
    lease?.ofPerson == false -> "You wait for it".takeIf { waiting }
    else -> null
}

/** What the person answers before the action runs. */
data class Question(val title: String, val text: String, val field: String, val required: Boolean)

/** Null for an action that needs no answer. */
fun Card.question(action: CardAction): Question? {
    val lease = lease ?: return null
    return when (action) {
        CardAction.DECLINE -> request?.let { Question("Keep ${device.name}?", "${it.owner} asks: ${it.reason}", "Message, which the agent sees", required = true) }
        CardAction.REVOKE -> stopping(action, lease, "This ends lease ${lease.id}.")
        CardAction.TAKE_OVER -> stopping(action, lease, "This ends lease ${lease.id} and gives ${device.name} to you, before anyone who waits.")
        else -> null
    }
}

private fun Card.stopping(action: CardAction, lease: Lease, outcome: String): Question {
    val command = if (runningSince != null) " It stops the command that ${lease.owner} runs now." else ""
    return Question("${action.label} ${device.name}?", outcome + command, "Reason, which the agent sees", required = false)
}

/** The [action] on this card, with what the person answered. */
fun Card.perform(action: CardAction, answer: String? = null, lengthSecs: Long? = null): Action {
    fun lease() = checkNotNull(lease) { "${device.name} has no lease." }.id
    return when (action) {
        CardAction.CLAIM -> Action.Claim(device.id, lengthSecs)
        CardAction.OUT_OF_SERVICE -> Action.OutOfService(device.id)
        CardAction.RESTORE -> Action.Restore(device.id)
        CardAction.QUEUE -> Action.Queue(device.id)
        CardAction.RELEASE, CardAction.GIVE_BACK -> Action.Release(lease())
        CardAction.DECLINE -> Action.Decline(lease(), checkNotNull(answer))
        CardAction.REVOKE -> Action.Revoke(lease(), answer)
        CardAction.TAKE_OVER -> Action.TakeOver(lease(), answer)
    }
}

/** The first device of a person that somebody asks for. */
fun Board.asked(): Card? = cards.firstOrNull { it.lease?.ofPerson == true && it.request != null }

/** The person answers with yes or no, so closing the question is a no. */
fun Card.noByClosing() = perform(CardAction.DECLINE, "no reason given")
