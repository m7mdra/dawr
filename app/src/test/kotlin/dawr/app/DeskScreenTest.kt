package dawr.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import dawr.core.Board
import dawr.core.Card
import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceState
import dawr.core.Event
import dawr.core.Lease
import dawr.core.Request
import dawr.core.Ticket
import dawr.core.Want
import dawr.core.WantedKind
import dawr.desk.Action
import dawr.desk.DeskState
import dawr.desk.LONG_RUN_SECS
import dawr.desk.actions
import dawr.desk.asked
import dawr.desk.byInterest
import dawr.desk.describe
import dawr.desk.noByClosing
import dawr.desk.question
import dawr.desk.stateText
import dawr.desk.summary
import java.awt.Dimension
import java.awt.Insets
import java.awt.Point
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
    fun `a claim that takes a while shows on its card`() = runComposeUiTest {
        val cards = arrayOf(Card(device(), null, null, null), Card(device(name = "Galaxy"), null, null, null))
        setContent { DeskTheme(inDark = false) { DeskScreen(DeskState(board(*cards), NOW, claiming = setOf("android:Pixel")), {}) } }

        onNodeWithText("Claiming").assertIsDisplayed()
        onAllNodesWithText("Claim").assertCountEquals(1)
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
    fun `a long name leaves room for the reason`() = screen(board(Card(device(), lease().copy(owner = "word ".repeat(800)), "adb logcat", NOW - 60))) {
        for (question in listOf("Revoke", "Take over")) {
            click(question)
            onNode(hasSetTextAction()).assertIsDisplayed().assertHeightIsAtLeast(40.dp)
            onNodeWithText("This ends lease 7", substring = true).assertIsDisplayed()
            click("Cancel")
        }
    }

    @Test
    fun `a long refusal stays small`() = runComposeUiTest {
        val messages = SnackbarHostState()
        setContent {
            LaunchedEffect(Unit) { messages.showSnackbar("word ".repeat(800) + "holds one.") }
            DeskTheme(inDark = false) { Messages(messages) }
        }

        assertTrue(onNodeWithText("word", substring = true).assertIsDisplayed().getUnclippedBoundsInRoot().height < 80.dp)
    }

    @Test
    fun `many warnings leave room for the devices`() = runComposeUiTest {
        val state = DeskState(board(Card(device(), null, null, null)), NOW, List(8) { "adb: cannot read number $it. " + "word ".repeat(100) })
        setContent { DeskTheme(inDark = false) { Box(Modifier.requiredSize(640.dp, 560.dp)) { DeskScreen(state, {}) } } }

        onNodeWithText("adb: cannot read number 0", substring = true).assertIsDisplayed()
        onNodeWithText("Claim").assertIsDisplayed().assertHeightIsAtLeast(28.dp)
    }

    @Test
    fun `the buttons keep their size on a full card`() {
        val lease = lease(ending = true).copy(grantedAt = NOW - 40_000)
        val card = Card(device(DeviceState.OFFLINE), lease, "./gradlew :feature:login:connectedDebugAndroidTest -Pclass=com.example.LoginTest", NOW - 39_000)
        runComposeUiTest {
            setContent { DeskTheme(inDark = false) { Box(Modifier.requiredSize(684.dp, 800.dp)) { DeskScreen(DeskState(board(card), NOW), {}) } } }

            onNodeWithText("Take over").assertIsDisplayed().assertHeightIsAtLeast(28.dp)
        }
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
    fun `a person reads who asks for their device, gives it back or declines with a message`() {
        val card = Card(device(), lease("human", idle = null), null, null, Request(7, 3, "payments", "one short test", NOW - 5))
        screen(board(card)) { actions ->
            onNodeWithText("payments asks: one short test").assertIsDisplayed()
            onAllNodesWithText("Release").assertCountEquals(0)

            click("Decline")
            onAllNodesWithText("Decline")[1].assertIsNotEnabled()
            onNode(hasSetTextAction()).performTextInput(" ten more minutes ")
            onAllNodesWithText("Decline")[1].performClick()
            click("Give it back")

            assertEquals(listOf(Action.Decline(7, "ten more minutes"), Action.Release(7)), actions)
        }
    }

    @Test
    fun `the window of a request has everything that an answer needs`() = runComposeUiTest {
        val actions = mutableListOf<Action>()
        val request = Request(7, 3, "payments", "one short test", NOW - 5)
        val card = Card(device(), lease("human"), null, null, request)
        setContent { DeskTheme(inDark = false) { RequestPanel(card, request, actions::add) } }

        onNodeWithText("payments asks for Pixel").assertIsDisplayed()
        onNodeWithText("one short test").assertIsDisplayed()
        onNodeWithText("Decline").assertIsNotEnabled()
        onNode(hasSetTextAction()).performTextInput(" ten more minutes ")
        listOf("Decline", "Give it back").forEach { click(it) }

        assertEquals(listOf(Action.Decline(7, "ten more minutes"), Action.Release(7)), actions)
        assertEquals(Action.Decline(7, "no reason given"), card.noByClosing())
    }

    @Test
    fun `a request opens a window only for a person`() {
        val request = Request(7, 3, "payments", "one short test", NOW - 5)
        val card = Card(device(), lease("human"), null, null, request)

        assertEquals(card, board(Card(device(), lease(), null, null, request), card).asked())
        assertEquals(null, board(card.copy(request = null)).asked())
    }

    @Test
    fun `the window of a request opens in the center of its screen`() {
        val size = Dimension(400, 200)

        assertEquals(Point(500, 380), centerOf(Rectangle(0, 0, 1400, 1000), Insets(40, 0, 80, 0), size))
        assertEquals(Point(-1130, 160), centerOf(Rectangle(-1920, -200, 1920, 960), Insets(0, 60, 40, 0), size))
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
    fun `real devices stand apart from emulators and simulators, whatever they are called`() {
        fun card(name: String, kind: DeviceKind, lease: Lease? = null) = Card(Device("x:$name", kind, name, name, null, DeviceState.ONLINE), lease, null, null)
        val board = board(card("Pixel", DeviceKind.ANDROID_EMU), card("iPhone 17 Simulator", DeviceKind.IOS_REAL), card("Phone", DeviceKind.IOS_SIM), card("Mac", DeviceKind.DESKTOP, lease()))

        screen(board) {
            fun top(text: String) = onNodeWithText(text).getUnclippedBoundsInRoot().top
            assertTrue(top("Real devices") < top("iPhone 17 Simulator"))
            assertTrue(maxOf(top("iPhone 17 Simulator"), top("Mac")) < top("Emulators and simulators"))
            assertTrue(top("Emulators and simulators") < minOf(top("Pixel"), top("Phone")))
            onNodeWithText("2 devices, 1 free").assertIsDisplayed()
            onAllNodesWithContentDescription("Apple").assertCountEquals(2)
            onAllNodesWithContentDescription("Android").assertCountEquals(1)
            onAllNodesWithContentDescription("Computer").assertCountEquals(1)
        }
        screen(board(card("Pixel", DeviceKind.ANDROID_EMU))) {
            onAllNodesWithText("Real devices").assertCountEquals(0)
            onNodeWithText("1 device, 1 free").assertIsDisplayed()
        }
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
