package dawr.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import dawr.core.Board
import dawr.core.Card
import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceState
import dawr.core.Event
import dawr.core.Lease
import dawr.core.Ticket
import dawr.core.Want
import dawr.core.WantedKind
import kotlin.test.Test
import kotlin.test.assertEquals

private const val NOW = 100_000L

@OptIn(ExperimentalTestApi::class)
class DeskScreenTest {
    private fun device(state: DeviceState = DeviceState.ONLINE, name: String = "Pixel") = Device("android:$name", DeviceKind.ANDROID_EMU, name, name, "Android 14", state)

    private fun lease(kind: String = "agent", idle: Long? = 1_800, ending: Boolean = false, confirmed: Boolean = true, expires: Long? = null) =
        Lease(7, "android:Pixel", "login-tests", kind, "login", NOW - 600, NOW - 120, idle, ending, confirmed, running = false, expiresAt = expires)

    private fun board(vararg cards: Card, queue: List<Ticket> = emptyList(), events: List<Event> = emptyList()) = Board(cards.toList(), queue, events)

    private fun ticket(id: Long, owner: String, kind: String = "agent", want: String = "{}") = Ticket(id, owner, kind, null, want, 0, NOW - 60)

    private fun screen(board: Board?, problem: String? = null, block: ComposeUiTest.(MutableList<Action>) -> Unit) = runComposeUiTest {
        val actions = mutableListOf<Action>()
        setContent { DeskTheme(inDark = false) { DeskScreen(DeskState(board, NOW, listOf("adb: cannot read X"), problem), actions::add) } }
        block(actions)
    }

    private fun ComposeUiTest.click(text: String) = onNodeWithText(text).performClick()

    @Test
    fun `a free device can be claimed for a time or taken out of service`() = screen(board(Card(device(), null, null, null))) { actions ->
        click("Claim")
        click("For 2 hours")
        click("Claim")
        click("Until I release it")
        click("Out of service")

        assertEquals(listOf(Action.Claim("android:Pixel", 7_200), Action.Claim("android:Pixel", null), Action.OutOfService("android:Pixel")), actions)
    }

    @Test
    fun `revoke and take over ask first and pass the reason on`() = screen(board(Card(device(), lease(), "adb logcat", NOW - 60))) { actions ->
        click("Revoke")
        onNodeWithText("This ends lease 7. It stops the command that login-tests runs now.").assertIsDisplayed()
        click("Cancel")
        assertEquals(emptyList(), actions)

        click("Take over")
        onNode(hasSetTextAction()).performTextInput(" a demo ")
        onAllNodesWithText("Take over")[1].performClick()
        click("Revoke")
        onAllNodesWithText("Revoke")[1].performClick()

        assertEquals(listOf(Action.TakeOver(7, "a demo"), Action.Revoke(7, null)), actions)
        onAllNodesWithText("Cancel").assertCountEquals(0)
    }

    @Test
    fun `a question about a lease closes when another one takes its place`() = runComposeUiTest {
        val actions = mutableListOf<Action>()
        var shown by mutableStateOf(lease())
        setContent { DeskTheme(inDark = false) { DeskScreen(DeskState(board(Card(device(), shown, null, null)), NOW), actions::add) } }
        click("Revoke")
        onNode(hasSetTextAction()).performTextInput("too long")

        shown = shown.copy(lastActivity = NOW)
        onNodeWithText("This ends lease 7.").assertIsDisplayed()
        shown = shown.copy(id = 8, owner = "payments")

        onNodeWithText("This ends lease", substring = true).assertDoesNotExist()
        click("Revoke")
        onNodeWithText("This ends lease 8.").assertIsDisplayed()
        onAllNodesWithText("Revoke")[1].performClick()
        assertEquals(listOf<Action>(Action.Revoke(8, null)), actions)
    }

    @Test
    fun `a held device can be released or queued for`() = screen(board(Card(device(), lease(), "adb logcat", null))) { actions ->
        onNodeWithText("Held 10m, idle 2m, ends in 28m").assertIsDisplayed()
        onNodeWithText("adb logcat").assertIsDisplayed()

        onAllNodesWithText("Queue")[0].performClick()
        click("Release")

        assertEquals(listOf(Action.Queue("android:Pixel"), Action.Release(7)), actions)
    }

    @Test
    fun `an ending lease can only be stopped`() = screen(board(Card(device(), lease(ending = true), "adb logcat", NOW - 60))) {
        onNodeWithText("Held 10m, free when its command ends").assertIsDisplayed()
        onAllNodesWithText("Release").assertCountEquals(0)
        onNodeWithText("Revoke").assertIsDisplayed()
    }

    @Test
    fun `a person sees their own lease and gives it back`() = screen(board(Card(device(), lease("human", idle = null, expires = NOW + 4_900), null, null))) { actions ->
        onNodeWithText("Yours").assertIsDisplayed()
        onNodeWithText("Held 10m, 1h 21m left").assertIsDisplayed()
        onAllNodesWithText("Revoke").assertCountEquals(0)

        click("Release")

        assertEquals(listOf<Action>(Action.Release(7)), actions)
    }

    @Test
    fun `tickets can be moved to the front and cancelled`() {
        val queue = listOf(ticket(1, "payments"), ticket(2, "me", "human", """{"device":"android:Pixel"}"""))
        screen(board(Card(device(), lease(), null, null), queue = queue)) { actions ->
            onNodeWithText("You wait for it").assertIsDisplayed()
            onAllNodesWithText("Queue").assertCountEquals(1)
            onNodeWithText("Any device, waiting 1m").assertIsDisplayed()
            onNodeWithText("Pixel, waiting 1m").assertIsDisplayed()

            click("Front")
            onAllNodesWithText("Cancel")[0].performClick()

            assertEquals(listOf(Action.Front(2), Action.Cancel(1)), actions)
        }
    }

    @Test
    fun `a command that runs too long and a lost device stand out`() =
        screen(board(Card(device(DeviceState.OFFLINE), lease(), "./gradlew connectedCheck", NOW - LONG_RUN_SECS - 60))) {
            onNodeWithText("Held 10m, running 2h 1m, longer than usual").assertIsDisplayed()
            onNodeWithText("The device is offline.").assertIsDisplayed()
        }

    @Test
    fun `problems, warnings and an empty ledger have a text`() {
        screen(null, problem = "disk full") {
            onNodeWithText("Cannot read the ledger: disk full. Dawr tries again every few seconds.").assertIsDisplayed()
            onNodeWithText("adb: cannot read X").assertIsDisplayed()
        }
        screen(board()) {
            onNodeWithText("0 free, 0 in use, nobody waits").assertIsDisplayed()
            onNodeWithText("No devices yet.", substring = true).assertIsDisplayed()
            onNodeWithText("Nobody waits for a device.").assertIsDisplayed()
            onNodeWithText("Nothing has happened yet.").assertIsDisplayed()
        }
    }

    @Test
    fun `events name the device`() =
        screen(board(Card(device(), null, null, null), events = listOf(Event(NOW, "idle_expired", "android:Pixel", 7, owner = "login-tests")))) {
            onNodeWithText("idle expired").assertIsDisplayed()
            onNodeWithText("Pixel  login-tests").assertIsDisplayed()
        }

    @Test
    fun `devices that someone holds come first`() {
        val cards = listOf(
            Card(device(DeviceState.OUT_OF_SERVICE, "a"), null, null, null),
            Card(device(DeviceState.SHUTDOWN, "b"), null, null, null),
            Card(device(name = "c"), null, null, null),
            Card(device(name = "d"), lease(), null, null),
        )
        val board = Board(cards, emptyList(), emptyList())

        assertEquals(listOf("d", "c", "b", "a"), board.byInterest().map { it.device.name })
        assertEquals("2 free, 1 in use, nobody waits", board.summary())
        assertEquals(listOf("In use", "Free", "Free, shut down", "Out of service"), board.byInterest().map { it.stateText() })
    }

    @Test
    fun `a wish reads as a sentence`() {
        val board = board(Card(device(), null, null, null))

        assertEquals("Any Android emulator, API 33 or later", board.describe(Want("android", WantedKind.EMULATOR, minOs = 33)))
        assertEquals("Any iOS real device, version 17 or later", board.describe(Want("ios", WantedKind.REAL, minOs = 17)))
        assertEquals("Any desktop device", board.describe(Want("desktop")))
        assertEquals("Pixel", board.describe(Want(device = "android:Pixel")))
        assertEquals("Galaxy", board.describe(Want(device = "Galaxy")))
    }
}
