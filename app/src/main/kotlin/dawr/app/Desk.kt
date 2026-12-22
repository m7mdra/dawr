package dawr.app

import dawr.core.ActionRefusedException
import dawr.core.Board
import dawr.core.DawrHome
import dawr.core.Device
import dawr.core.DeviceProvider
import dawr.core.Ledger
import dawr.core.Refresh
import dawr.core.board
import dawr.core.cancelAsPerson
import dawr.core.claimAsPerson
import dawr.core.grantQueue
import dawr.core.moveToFront
import dawr.core.queueAsPerson
import dawr.core.reap
import dawr.core.refreshDevices
import dawr.core.releaseAsPerson
import dawr.core.restore
import dawr.core.revoke
import dawr.core.takeOutOfService
import dawr.core.takeOver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock

/** [board] is null until the ledger was read, and stays when it cannot be read any more. [warnings] are from the last look. */
data class DeskState(
    val board: Board? = null,
    val now: Long = 0,
    val warnings: List<String> = emptyList(),
    val problem: String? = null,
)

/** What a person can do. */
sealed interface Action {
    data class Claim(val deviceId: String, val lengthSecs: Long?) : Action
    data class Queue(val deviceId: String) : Action
    data class Release(val leaseId: Long) : Action
    data class Revoke(val leaseId: Long, val reason: String?) : Action
    data class TakeOver(val leaseId: Long, val reason: String?) : Action
    data class OutOfService(val deviceId: String) : Action
    data class Restore(val deviceId: String) : Action
    data class Cancel(val ticketId: Long) : Action
    data class Front(val ticketId: Long) : Action
}

/** Everything behind the window. Its functions block, so nobody calls them from the thread of the window. */
class Desk(private val home: DawrHome, private val providers: List<DeviceProvider>, private val clock: Clock, private val person: String) {
    private val current = MutableStateFlow(DeskState())
    val state: StateFlow<DeskState> = current.asStateFlow()

    /** Why an action did not work. */
    val refusals = Channel<String>(Channel.UNLIMITED)

    /** Devices that a ticket of the person has got. */
    val grants = Channel<Device>(Channel.UNLIMITED)

    /** Null while a look runs, because the answer before it can be wrong by now. */
    @Volatile private var lastAnswer: Refresh? = null
    @Volatile private var lastLook: Long? = null

    /** Keeps the ledger and the state up to date until it is cancelled. */
    suspend fun run(watched: () -> Boolean): Unit = coroutineScope {
        launch(Dispatchers.IO) {
            while (true) {
                refresh()
                delay(REFRESH_MS)
            }
        }
        launch(Dispatchers.IO) {
            while (true) {
                if (wantsLook(watched())) look()
                delay(CHECK_MS)
            }
        }
    }

    /** A look starts several tools, so there are few of them while nobody watches or waits. */
    fun wantsLook(watched: Boolean): Boolean {
        val last = lastLook ?: return true
        val busy = watched || state.value.board?.queue.orEmpty().isNotEmpty()
        return now() - last !in 0 until if (busy) BUSY_LOOK_SECS else QUIET_LOOK_SECS
    }

    /** Ends what nobody uses any more and reads the ledger. */
    @Synchronized
    fun refresh() {
        val before = state.value
        val after = try {
            before.copy(board = withLedger { it.reap(now()); it.board() }, now = now(), problem = null)
        } catch (failure: Exception) {
            before.copy(problem = describe(failure))
        }
        current.update { after.copy(warnings = it.warnings) }
        if (before.board != null && after.board != null) {
            granted(before.board, after.board).forEach(grants::trySend)
            if (after.board.queue.isNotEmpty() && leases(before.board).any { it !in leases(after.board) }) lastLook = null
        }
    }

    /** Looks for devices and gives the free ones to the queue. Returns the ids of those that answered. */
    fun look(): Set<String> {
        lastLook = now()
        lastAnswer = null
        val answer = try {
            withLedger { ledger -> ledger.refreshDevices(providers, clock).also { ledger.grantQueue(it.answered, now()) } }
        } catch (failure: Exception) {
            current.update { it.copy(warnings = listOf(describe(failure))) }
            null
        }
        lastAnswer = answer
        if (answer != null) current.update { it.copy(warnings = answer.warnings) }
        refresh()
        return answer?.answered.orEmpty()
    }

    fun perform(action: Action) {
        val fresh = lastAnswer?.takeIf { now() - it.startedAt.epochSecond in 0..ANSWER_SECS }?.answered
        // Only a claim needs a device at once. The next look serves a ticket.
        val answered = fresh ?: if (action is Action.Claim) look() else emptySet()
        try {
            withLedger { perform(it, action, answered) }
        } catch (refused: ActionRefusedException) {
            refusals.trySend(checkNotNull(refused.message))
        } catch (failure: Exception) {
            refusals.trySend("That did not work: ${describe(failure)}")
        }
        refresh()
        if (action is Action.Restore) lastLook = null
    }

    private fun perform(ledger: Ledger, action: Action, answered: Set<String>) {
        when (action) {
            is Action.Claim -> ledger.claimAsPerson(action.deviceId, person, null, action.lengthSecs, answered, now())
            is Action.Queue -> ledger.queueAsPerson(action.deviceId, person, null, answered, now())
            is Action.Release -> ledger.releaseAsPerson(action.leaseId, now())
            is Action.Revoke -> ledger.revoke(action.leaseId, action.reason, now())
            is Action.TakeOver -> ledger.takeOver(action.leaseId, person, action.reason, answered, now())
            is Action.OutOfService -> ledger.takeOutOfService(action.deviceId, now())
            is Action.Restore -> ledger.restore(action.deviceId, now())
            is Action.Cancel -> ledger.cancelAsPerson(action.ticketId, now())
            is Action.Front -> ledger.moveToFront(action.ticketId, now())
        }
    }

    /** One connection serves one thread, so each use opens its own. */
    private fun <T> withLedger(block: (Ledger) -> T): T = Ledger.open(home).use(block)

    private fun leases(board: Board) = board.cards.mapNotNull { it.lease?.id }

    private fun granted(before: Board, after: Board): List<Device> {
        val served = before.queue.filter { ticket -> ticket.ownerKind == "human" && after.queue.none { it.id == ticket.id } }.map { it.wants.device }
        return after.cards.filter { it.lease?.ofPerson == true && it.device.id in served && it.lease?.id !in leases(before) }.map { it.device }
    }

    private fun describe(failure: Exception) = (failure.message ?: failure.javaClass.simpleName).replace(Regex("\\s+"), " ")

    private fun now() = clock.instant().epochSecond

    private companion object {
        const val REFRESH_MS = 2_000L
        const val CHECK_MS = 500L
        const val BUSY_LOOK_SECS = 5L
        const val QUIET_LOOK_SECS = 60L
        const val ANSWER_SECS = 10L
    }
}
