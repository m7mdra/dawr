package dawr.desk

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
import dawr.core.declineAsPerson
import dawr.core.grantQueue
import dawr.core.moveToFront
import dawr.core.noteUseOfTerminal
import dawr.core.queueAsPerson
import dawr.core.reap
import dawr.core.refreshDevices
import dawr.core.releaseAsPerson
import dawr.core.restore
import dawr.core.revoke
import dawr.core.takeOutOfService
import dawr.core.takeOver
import dawr.core.takeRequestsToPeople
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
import java.util.concurrent.locks.ReentrantLock

/**
 * [board] is null until the ledger was read, and stays when it cannot be read any more. [warnings] are from the last look.
 * [claiming] holds the devices that the person has asked for and not got yet.
 */
data class DeskState(
    val board: Board? = null,
    val now: Long = 0,
    val warnings: List<String> = emptyList(),
    val problem: String? = null,
    val claiming: Set<String> = emptySet(),
)

/** What a person can do. The event log keeps the [name] and what it was done to. */
sealed interface Action {
    val name: String
    val deviceId: String? get() = null
    val leaseId: Long? get() = null
    val ticketId: Long? get() = null

    data class Claim(override val deviceId: String, val lengthSecs: Long?) : Action {
        override val name get() = "claim"
    }

    data class Queue(override val deviceId: String) : Action {
        override val name get() = "queue"
    }

    data class Release(override val leaseId: Long) : Action {
        override val name get() = "release"
    }

    data class Decline(override val leaseId: Long, val message: String) : Action {
        override val name get() = "decline"
    }

    data class Revoke(override val leaseId: Long, val reason: String?) : Action {
        override val name get() = "revoke"
    }

    data class TakeOver(override val leaseId: Long, val reason: String?) : Action {
        override val name get() = "take over"
    }

    data class OutOfService(override val deviceId: String) : Action {
        override val name get() = "out of service"
    }

    data class Restore(override val deviceId: String) : Action {
        override val name get() = "restore"
    }

    data class Cancel(override val ticketId: Long) : Action {
        override val name get() = "cancel"
    }

    data class Front(override val ticketId: Long) : Action {
        override val name get() = "front"
    }
}

/** Where the person acts. Agents read the [text] when the person ends their lease. */
enum class Place(val text: String) { APP("the app"), TERMINAL("dawr ui") }

data class News(val title: String, val text: String)

/** Everything behind the window of the app and behind `dawr ui`. Its functions block, so nobody calls them from the thread that draws. */
class Desk(
    private val home: DawrHome,
    private val providers: List<DeviceProvider>,
    private val clock: Clock,
    private val person: String,
    private val place: Place = Place.APP,
) {
    private val current = MutableStateFlow(DeskState())
    val state: StateFlow<DeskState> = current.asStateFlow()

    /** Why an action did not work. */
    val refusals = Channel<String>(Channel.UNLIMITED)

    /** What the person should hear when the window is closed too. */
    val news = Channel<News>(Channel.UNLIMITED)

    private val reaping = ReentrantLock()
    @Volatile private var reapProblem: String? = null

    /** Held by a look, so a claim can wait for it. */
    private val looking = Any()

    /** Null while a look runs, because the answer before it can be wrong by now. */
    @Volatile private var lastAnswer: Refresh? = null
    @Volatile private var lastLook: Long? = null

    /** Keeps the ledger and the state up to date until it is cancelled. */
    suspend fun run(watched: () -> Boolean): Unit = coroutineScope {
        launch(Dispatchers.IO) {
            while (true) {
                reap()
                delay(REFRESH_MS)
            }
        }
        launch(Dispatchers.IO) {
            while (true) {
                read()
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
    fun refresh() {
        reap()
        read()
    }

    /** This can wait for a device that hangs, so nobody waits for it. */
    private fun reap() {
        if (!reaping.tryLock()) return
        try {
            withLedger { it.reap(now()) }
            reapProblem = null
        } catch (failure: Exception) {
            reapProblem = describe(failure)
        } finally {
            reaping.unlock()
        }
    }

    @Synchronized
    private fun read() {
        val before = state.value
        val after = try {
            withLedger { ledger ->
                val board = ledger.board()
                // Last, because a request that was taken is not told again.
                ledger.takeRequestsToPeople(now()).forEach { news.trySend(News("${it.owner} asks for ${board.nameOf(it.leaseId)}", it.reason)) }
                before.copy(board = board, now = now(), problem = reapProblem)
            }
        } catch (failure: Exception) {
            before.copy(problem = describe(failure))
        }
        current.update { after.copy(warnings = it.warnings, claiming = it.claiming) }
        if (before.board != null && after.board != null) {
            granted(before.board, after.board).forEach { news.trySend(News("${it.name} is yours", "Release it in Dawr when you are done.")) }
            if (after.board.queue.isNotEmpty() && leases(before.board).any { it !in leases(after.board) }) lastLook = null
        }
    }

    /** Looks for devices and gives the free ones to the queue. Returns the ids of those that answered. */
    fun look(): Set<String> = synchronized(looking) {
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
        answer?.answered.orEmpty()
    }

    private fun freshAnswer() = lastAnswer?.takeIf { now() - it.startedAt.epochSecond in 0..ANSWER_SECS }?.answered

    fun perform(action: Action) {
        if (action !is Action.Claim) return perform(action, freshAnswer().orEmpty()) // The next look serves a ticket.
        current.update { it.copy(claiming = it.claiming + action.deviceId) }
        perform(action, freshAnswer() ?: synchronized(looking) { freshAnswer() ?: look() })
        current.update { it.copy(claiming = it.claiming - action.deviceId) }
    }

    private fun perform(action: Action, answered: Set<String>) {
        try {
            withLedger { ledger ->
                perform(ledger, action, answered)
                if (place == Place.TERMINAL) ledger.noteUse(action)
            }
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
            is Action.Release -> ledger.releaseAsPerson(action.leaseId, now(), place.text)
            is Action.Decline -> ledger.declineAsPerson(action.leaseId, action.message, now())
            is Action.Revoke -> ledger.revoke(action.leaseId, action.reason, now())
            is Action.TakeOver -> ledger.takeOver(action.leaseId, person, action.reason, answered, now())
            is Action.OutOfService -> ledger.takeOutOfService(action.deviceId, now())
            is Action.Restore -> ledger.restore(action.deviceId, now())
            is Action.Cancel -> ledger.cancelAsPerson(action.ticketId, now(), place.text)
            is Action.Front -> ledger.moveToFront(action.ticketId, now())
        }
    }

    /** An agent could open a terminal, so the event log shows what was done there. */
    private fun Ledger.noteUse(action: Action) = noteUseOfTerminal(action.name, person, action.deviceId, action.leaseId, action.ticketId, now())

    /** One connection serves one thread, so each use opens its own. */
    private fun <T> withLedger(block: (Ledger) -> T): T = Ledger.open(home, providers).use(block)

    private fun Board.nameOf(leaseId: Long) = cards.firstOrNull { it.lease?.id == leaseId }?.device?.name ?: "your device"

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
