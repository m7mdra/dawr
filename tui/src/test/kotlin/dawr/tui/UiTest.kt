package dawr.tui

import dawr.core.Board
import dawr.core.Card
import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceState
import dawr.core.Event
import dawr.core.Lease
import dawr.core.Request
import dawr.core.Ticket
import dawr.desk.Action
import dawr.desk.CardAction
import dawr.desk.DeskState
import dawr.desk.LONG_RUN_SECS
import dawr.desk.Option
import dawr.desk.Release
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val NOW = 100_000L

class UiTest {
    private val actions = mutableListOf<Action>()
    private var time = 10_000L
    private var chosen = 0
    private val ui = Ui(
        { time }, actions::add,
        { listOf(Option("Open at login (installed app only)", false) { chosen = 1 }, Option("Look for updates", true) { chosen = 2 }) },
        ZoneOffset.UTC,
    ).apply { resize(80, 40) }
    private val text get() = "${ui.draw()}"

    private fun device(name: String = "Pixel", state: DeviceState = DeviceState.ONLINE, kind: DeviceKind = DeviceKind.ANDROID_EMU) = Device("android:$name", kind, name, name, "Android 14", state)

    private fun lease(kind: String = "agent", id: Long = 7, ending: Boolean = false) =
        Lease(id, "android:Pixel", "login-tests", kind, "login", NOW - 600, NOW - 120, 1_800.takeIf { kind == "agent" }?.toLong(), ending, confirmed = true, running = false)

    private fun free(name: String = "Pixel") = Card(device(name), null, null, null)
    private fun ticket(id: Long, owner: String, kind: String = "agent", want: String = "{}") = Ticket(id, owner, kind, null, want, 0, NOW - 60)

    /** The keys of a person come long after the change that they saw. */
    private fun show(vararg cards: Card, queue: List<Ticket> = emptyList(), events: List<Event> = emptyList(), claiming: Set<String> = emptySet()) {
        ui.show(DeskState(Board(cards.toList(), queue, events), NOW, claiming = claiming))
        time += 5_000
    }

    /** Each character is a key, and `<ENTER>` is one with a name. */
    private fun press(keys: String) = Regex("<(\\w+)>|(.)").findAll(keys).forEach { (key) ->
        ui.press(if (key.length > 1) Key.Named.valueOf(key.trim('<', '>')) else Key.Typed(key))
    }

    private operator fun MatchResult.component1() = value

    private fun row(text: String) = "${ui.draw()}".lines().indexOfFirst { text in it }

    @Test
    fun `a free device can be claimed for a time or taken out of service`() {
        show(free())
        press("c<DOWN><DOWN><DOWN><ENTER>")
        press("c1")
        press("<ENTER>s")
        press("<ENTER><DOWN><ENTER>")

        assertEquals(listOf(Action.Claim("android:Pixel", 7_200), Action.Claim("android:Pixel", null), Action.OutOfService("android:Pixel"), Action.OutOfService("android:Pixel")), actions)
    }

    @Test
    fun `a card shows what the app shows`() {
        val command = "./gradlew :feature:login:connectedDebugAndroidTest -Pclass=com.example.LoginTest"
        show(Card(device(), lease(), command, NOW - 60), Card(device("Galaxy", DeviceState.OUT_OF_SERVICE), null, null, null))

        listOf(
            "0 free, 1 in use, nobody waits", "Emulators and simulators  2 devices, 0 free", "Pixel", "\u25CF In use", "Android 14 emulator", "login-tests  login",
            "Held 10m, running 1m", "$ ./gradlew :feature:login:connectedDebugAndroidTest", "-Pclass=com.example.LoginTest",
            "u Queue  r Release  v Revoke  t Take over", "Galaxy", "\u25CF Out of service", "e Restore",
        ).forEach { assertContains(text, it) }
    }

    @Test
    fun `a command that runs too long and a lost device stand out`() {
        show(Card(device(state = DeviceState.OFFLINE), lease(), "./gradlew connectedCheck", NOW - LONG_RUN_SECS - 60))

        val canvas = ui.draw()
        listOf("Held 10m, running 2h 1m, longer than usual", "The device is offline.").forEach { line ->
            val y = "$canvas".lines().indexOfFirst { line in it }
            assertEquals(Color.WARNING, canvas.styleAt(2, y).color, line)
        }
    }

    @Test
    fun `revoke and take over ask first and pass the reason on`() {
        show(Card(device(), lease(), "adb logcat", NOW - 60))
        press("v")
        assertContains(text, "This ends lease 7. It stops the command that login-tests")
        press("<ESCAPE>")
        assertEquals(emptyList(), actions)

        press("t a demox<BACKSPACE> <ENTER>")
        press("v<ENTER>")

        assertEquals(listOf(Action.TakeOver(7, "a demo"), Action.Revoke(7, null)), actions)
    }

    @Test
    fun `what a person types goes nowhere when the lease ends under their question`() {
        show(Card(device(), lease(), null, null))
        press("vtoo lo")
        ui.show(DeskState(Board(listOf(Card(device(), lease(id = 8), null, null)), emptyList(), emptyList()), NOW))
        press("ng, sorry crvt")
        assertContains(text, "This is over. The device has changed in the meantime.")
        press("<ENTER>")

        assertFalse("This is over" in text)
        assertEquals(emptyList(), actions)
        press("v")
        assertContains(text, "This ends lease 8.")
    }

    @Test
    fun `a question stays open while its lease goes on`() {
        show(Card(device(), lease(), null, null))
        press("vtoo ")
        show(Card(device(), lease().copy(lastActivity = NOW), "adb logcat", NOW))
        press("long<ENTER>")

        assertEquals(listOf<Action>(Action.Revoke(7, "too long")), actions)
    }

    @Test
    fun `a letter that comes right after a change does nothing`() {
        show(Card(device(), lease("human"), null, null))
        ui.show(DeskState(Board(listOf(Card(device(), lease(id = 8), null, null)), emptyList(), emptyList()), NOW))
        press("r")
        assertEquals(emptyList(), actions)

        time += 1_000
        press("r")
        assertEquals(listOf<Action>(Action.Release(8)), actions)
    }

    @Test
    fun `keys that do not act on the card work right after a change`() {
        show(Card(device(), lease("human"), null, null), free("b"))
        fun change(id: Long) = ui.show(DeskState(Board(listOf(Card(device(), lease(id = id), null, null), free("b")), emptyList(), emptyList()), NOW))
        change(8)
        press("p")
        assertEquals(-1, row("Nobody waits for a device."))
        press("<DOWN>")
        time += 1_000
        press("s")
        assertEquals(listOf<Action>(Action.OutOfService("android:b")), actions)

        press("<UP>")
        change(9)
        press("q")
        assertTrue(ui.wantsToQuit)
    }

    @Test
    fun `a letter for a ticket that has just left does not hit the next one`() {
        show(free(), queue = listOf(ticket(1, "payments"), ticket(2, "search")))
        press("<TAB><ENTER>")
        ui.show(DeskState(Board(listOf(free()), listOf(ticket(2, "search")), emptyList()), NOW))
        press("c")
        assertEquals(emptyList(), actions)

        time += 1_000
        press("c")
        assertEquals(listOf<Action>(Action.Cancel(2)), actions)
    }

    @Test
    fun `an ending lease can only be stopped`() {
        show(Card(device(), lease(ending = true), "adb logcat", NOW - 60))
        press("r")

        assertContains(text, "Held 10m, free when its command ends")
        assertContains(text, "u Queue  v Revoke  t Take over")
        assertEquals(emptyList(), actions)
    }

    @Test
    fun `a request opens a box with a bell, and yes gives the device back`() {
        val card = Card(device(), lease("human"), null, null, Request(7, 3, "payments", "one short test", NOW - 5))
        ui.show(DeskState(Board(listOf(card), emptyList(), emptyList()), NOW))
        assertTrue(ui.takeBell())
        assertFalse(ui.takeBell())
        assertContains(text, "payments asks for Pixel")
        assertContains(text, "one short test")

        press("y<ESCAPE>")
        assertEquals(emptyList(), actions, "keys for what was there before")
        time += 2_000
        press("<ENTER>q")
        assertEquals(emptyList(), actions, "neither yes nor no")
        assertFalse(ui.wantsToQuit)
        press("y")
        assertEquals(listOf<Action>(Action.Release(7)), actions)

        show(card)
        assertFalse("payments asks for Pixel" in text, "the board is a moment behind")
        time += 5_000
        show(card)
        assertContains(text, "payments asks for Pixel", message = "the answer did not work")
        assertFalse(ui.takeBell())
    }

    @Test
    fun `a no has a message, and closing the box is a no`() {
        val card = Card(device(), lease("human"), null, null, Request(7, 3, "payments", "one short test", NOW - 5))
        show(card)
        press("n<ENTER> ten more minutes <ENTER>")
        show(free())
        show(card.copy(request = Request(7, 4, "search", "me too", NOW)))
        press("<ESCAPE>")
        show(card.copy(request = Request(7, 5, "maps", "and me", NOW)))
        press("<DOWN><DOWN><ENTER>later<ESCAPE>")

        assertEquals(listOf<Action>(Action.Decline(7, "ten more minutes"), Action.Decline(7, "no reason given"), Action.Decline(7, "no reason given")), actions)
    }

    @Test
    fun `a request waits while the person types`() {
        val asked = Card(device(), lease("human"), null, null, Request(7, 3, "payments", "one short test", NOW - 5))
        val other = Card(device("Galaxy"), lease(id = 9), null, null)
        show(asked.copy(request = null), other)
        press("<DOWN>v")
        show(asked, other)
        assertTrue(ui.takeBell())
        assertContains(text, "payments asks for Pixel. Close this box to answer.")

        press("yes, my turn<ENTER>")

        assertEquals(listOf<Action>(Action.Revoke(9, "yes, my turn")), actions)
        assertContains(text, "Yes, give it back")
    }

    @Test
    fun `a request that is over closes its box`() {
        val card = Card(device(), lease("human"), null, null, Request(7, 3, "payments", "one short test", NOW - 5))
        show(card)
        show(card.copy(request = null))
        assertFalse("payments" in text)

        show(card.copy(request = Request(7, 4, "search", "me too", NOW)))
        press("nten mo")
        show(card.copy(request = null))
        press("re")
        assertContains(text, "This is over.")
        assertEquals(emptyList(), actions)
    }

    @Test
    fun `a declined card offers the same as the app`() {
        val card = Card(device(), lease("human"), null, null, Request(7, 3, "payments", "one short test", NOW - 5))
        show(card)
        press("y")
        actions.clear()
        ui.show(DeskState(Board(listOf(card), emptyList(), emptyList()), NOW))

        assertContains(text, "payments asks: one short test")
        assertContains(text, "g Give it back  d Decline")
        press("d<ENTER>not ")
        ui.show(DeskState(Board(listOf(card.copy(request = card.request?.copy(seen = true))), emptyList(), emptyList()), NOW))
        press("now<ENTER>")
        assertEquals(listOf<Action>(Action.Decline(7, "not now")), actions)
    }

    @Test
    fun `the selection stays on its device`() {
        show(free("a"), free("b"), free("c"))
        press("j")
        show(free("a"), Card(device("c"), lease(), null, null), free("b"))
        press("s")
        show(free("a"), Card(device("c"), lease(), null, null))
        press("s")

        assertEquals(listOf<Action>(Action.OutOfService("android:b"), Action.OutOfService("android:a")), actions)
    }

    @Test
    fun `the arrows follow the columns, also into the next section`() {
        fun real(name: String) = Card(device(name, kind = DeviceKind.ANDROID_REAL), null, null, null)
        ui.resize(100, 60)
        show(real("a"), real("b"), real("c"), free("x"), free("y"))
        fun selectedAfter(keys: String): String {
            press("<HOME>${keys}s")
            return (actions.last() as Action.OutOfService).deviceId.removePrefix("android:")
        }

        assertEquals(listOf("a", "b", "c", "c", "y", "y", "a", "x"), listOf("", "l", "j", "lj", "ljl<RIGHT>", "<END>", "<END><UP><UP>k", "<END>h").map(::selectedAfter))
    }

    @Test
    fun `the columns follow the width`() {
        fun columns(width: Int): Int {
            ui.resize(width, 60)
            show(*Array(6) { free("device-$it") })
            return "${ui.draw()}".lines().maxOf { line -> Regex("device-").findAll(line).count() }
        }

        assertEquals(listOf(1, 1, 2, 3, 4), listOf(60, 80, 100, 140, 200).map(::columns))
    }

    @Test
    fun `a terminal without a size gets the usual one`() {
        val ui = Ui({ time }, actions::add)
        ui.resize(0, 0)

        assertEquals(listOf(80, 24), ui.draw().let { listOf(it.width, it.height) })
    }

    @Test
    fun `a low screen scrolls to the selected card`() {
        ui.resize(80, 20)
        show(*Array(9) { free("device-$it") })
        press("p")
        assertTrue(row("device-0") >= 0 && row("device-8") < 0)
        assertContains(text, "\u2193 more")

        press("<END>")
        assertTrue(row("device-8") >= 0 && row("device-0") < 0)
        assertContains(text, "\u2191 more")
        press("<HOME>")
        assertContains(text, "Emulators and simulators")
    }

    @Test
    fun `tickets can be moved to the front and cancelled`() {
        show(Card(device(), lease(), null, null), queue = listOf(ticket(1, "payments"), ticket(2, "me", "human", """{"device":"android:Pixel"}""")))
        listOf("You wait for it", "payments", "Any device, waiting 1m", "You", "Pixel, waiting 1m").forEach { assertContains(text, it) }

        press("<TAB>fc")
        assertEquals(emptyList(), actions, "no ticket is selected in the small panel")
        press("<ENTER>f")
        assertEquals(emptyList(), actions, "the first one is in front")
        press("<DOWN>f<ENTER><DOWN><ENTER><UP>c")

        assertEquals(listOf(Action.Front(2), Action.Cancel(2), Action.Cancel(1)), actions)
    }

    @Test
    fun `enter opens the queue on the full screen and escape goes back`() {
        show(free(), queue = List(30) { ticket(it + 1L, "agent-$it").copy(purpose = "purpose-$it") })
        press("<TAB>")
        assertFalse("purpose-0" in text)
        assertContains(text, "enter Full screen")

        press("<ENTER>")
        assertContains(text, "\u203A agent-0")
        assertContains(text, "purpose-0")
        assertFalse("Emulators and simulators" in text, "it has the whole screen")
        press("<END>")
        assertContains(text, "\u203A agent-29")
        press("<ENTER>")
        assertContains(text, "Ticket of agent-29")

        press("<ESCAPE>")
        assertContains(text, "\u203A agent-29", message = "the first one closes the box")
        press("<ESCAPE>")
        assertContains(text, "Emulators and simulators")
        assertContains(text, "enter Full screen")
        press("<ESCAPE>s")
        assertEquals(listOf<Action>(Action.OutOfService("android:Pixel")), actions)
    }

    @Test
    fun `the arrows go from the cards to the panels and back`() {
        show(free("a"), free("b"))
        press("<DOWN>")
        assertContains(text, "enter Actions")
        press("<DOWN><RIGHT><ENTER>")
        assertContains(text, "Nothing has happened yet.")
        assertFalse("Nobody waits for a device." in text)
        press("<ESCAPE><LEFT><ENTER>")
        assertContains(text, "Nobody waits for a device.")
        assertFalse("Nothing has happened yet." in text)
        press("<TAB>")
        assertContains(text, "Nothing has happened yet.")
        press("<ESCAPE><UP>s")
        assertEquals(listOf<Action>(Action.OutOfService("android:b")), actions)

        press("p<DOWN>s")
        assertEquals(2, actions.size, "hidden panels stay hidden")
    }

    @Test
    fun `events have the time and the device, and older ones stay on the screen`() {
        val events = List(60) { Event(NOW - it, "idle_expired", "android:Pixel", 7, owner = "agent-$it") }
        show(free(), events = events)
        assertContains(text, "03:46:40  idle expired")
        assertContains(text, "Pixel  agent-0")

        ui.resize(80, 20)
        press("<BACK_TAB><ENTER>")
        ui.draw()
        press(" <DOWN>")
        val before = text.lines().first { "agent-" in it }
        show(free(), events = listOf(Event(NOW, "granted", "android:Pixel")) + events)

        assertEquals(before, text.lines().first { "agent-" in it })
        assertContains(text, "1970-01-02 03:46")
        assertContains(text, "newer")
        assertContains(text, "\u2193 more")
        press("<END>")
        assertContains(text, "agent-59")
        assertFalse("more" in text)
        press("b")
        assertFalse("agent-59" in text)
        press("<ESCAPE><ENTER>")
        assertContains(text, "granted", message = "it starts with the newest again")
    }

    @Test
    fun `the full screen shows the whole text of an event and scrolls by line`() {
        val command = (1..200).joinToString(" ") { "word-$it" }
        for (width in listOf(40, 100)) {
            ui.resize(width, 20)
            show(free(), events = listOf(Event(NOW, "exec", owner = "one", detail = command), Event(NOW, "granted", owner = "two")))
            press("<BACK_TAB><ENTER>")
            val seen = mutableListOf(text)
            repeat(100) { press("<DOWN>"); seen += text }
            (1..200).forEach { word -> assertTrue(seen.any { Regex("word-$word\\b") in it }, "word-$word at $width") }
            assertContains(text, "two")
            repeat(100) { press("<UP>") }
            assertEquals(seen.first(), text)
            press("<ESCAPE><ESCAPE>")
        }
    }

    @Test
    fun `older events are read while the person scrolls`() {
        fun events(count: Int) = List(count) { Event(NOW - it, "exec", owner = "agent-$it") }
        show(free(), events = events(200))
        repeat(3) { ui.draw() }
        assertEquals(200, ui.wantedEvents)

        press("<BACK_TAB><ENTER>")
        repeat(3) { ui.draw() }
        assertEquals(1_200, ui.wantedEvents)
        show(free(), events = events(1_200))
        ui.draw()
        assertEquals(1_200, ui.wantedEvents, "enough for now")
        press("<END>")
        val before = text.lines().first { "agent-" in it }
        assertEquals(2_200, ui.wantedEvents)
        show(free(), events = events(1_300))
        assertEquals(before, text.lines().first { "agent-" in it })
        press("<END>")
        ui.draw()
        assertEquals(2_200, ui.wantedEvents, "there are no more")

        press("<ESCAPE>")
        assertEquals(200, ui.wantedEvents)
    }

    @Test
    fun `the queue and the events can be hidden, and get more or less room`() {
        show(free())
        val height = text.lines().size - row("Queue")
        press("+++")
        assertEquals(height + 3, text.lines().size - row("Queue"))
        press("-----")
        assertEquals(height - 2, text.lines().size - row("Queue"))
        press("p")
        assertEquals(-1, row("Nobody waits for a device."))
        press("p")
        assertNotEquals(-1, row("Nobody waits for a device."))
    }

    @Test
    fun `options, keys and an update have their place`() {
        show(free())
        ui.show(Release("1.2.0", "https://example.org"))
        assertContains(text, "Dawr 1.2.0 is available")

        press("o1")
        assertEquals(0, chosen, "it is off")
        press("<ENTER>")
        assertEquals(2, chosen)
        press("?")
        CardAction.entries.forEach { assertContains(it.label.lowercase(), it.key) }
        assertContains(text, "Go to the queue, the events and back")
        press("<ESCAPE>")
        ui.say("That did not work: disk full")
        assertContains(text, "That did not work: disk full")
        time += 10_000
        assertFalse("disk full" in text)
        press("q")
        assertTrue(ui.wantsToQuit)
    }

    @Test
    fun `every key has one meaning`() {
        val taken = "hjklpoqb?+-= ".toList() + CardAction.entries.map { it.key }

        assertEquals(taken.distinct(), taken)
    }

    @Test
    fun `pasted text only goes into a text field`() {
        show(Card(device(), lease(), null, null))
        press("<PASTE_START>rcvt<ENTER>q<PASTE_END>")
        assertEquals(emptyList(), actions)
        assertFalse(ui.wantsToQuit)

        press("v<PASTE_START>two<ENTER>lines<PASTE_END>")
        assertEquals(emptyList(), actions)
        press("<ENTER>")
        assertEquals(listOf<Action>(Action.Revoke(7, "two lines")), actions)
    }

    @Test
    fun `problems, warnings and an empty ledger have a text`() {
        ui.show(DeskState(null, NOW, listOf("adb: cannot read X"), "disk full"))
        assertContains(text, "Cannot read the ledger: disk full.")
        assertContains(text, "adb: cannot read X")
        press("<ENTER>crjk<TAB>c<ENTER>")

        ui.show(DeskState(Board(emptyList(), emptyList(), emptyList()), NOW, List(8) { "adb: cannot read number $it" }))
        press("<ESCAPE><ESCAPE><ENTER>crjk")
        listOf("number 1", "6 more warnings", "0 free, 0 in use, nobody waits", "No devices yet.", "Nobody waits for a device.", "Nothing has happened yet.").forEach { assertContains(text, it) }
        assertEquals(emptyList(), actions)
    }

    @Test
    fun `every size of the terminal works, with every box and long names`() {
        val long = "word ".repeat(200)
        val cards = arrayOf(
            Card(device(long), lease().copy(owner = long, purpose = long), long, NOW - 60),
            Card(device("Galaxy"), lease("human", id = 8), long, null),
            free("a"), free("b"), free("c"),
        )
        val queue = List(5) { ticket(it + 1L, long) }
        val events = List(9) { Event(NOW, "exec", owner = long, detail = long) }
        for (keys in listOf("", "<ENTER>", "v", "c", "?", "o", "<TAB>", "<TAB><ENTER>", "<TAB><ENTER><ENTER>", "<TAB><TAB>", "<TAB><TAB><ENTER><DOWN>", "p", "request")) {
            for (width in listOf(1, 20, 30, 31, 45, 79, 80, 92, 200)) for (height in listOf(1, 7, 8, 9, 12, 15, 24, 60)) {
                ui.resize(width, height)
                val request = Request(8, width * 1_000L + height, long, long, NOW).takeIf { keys == "request" }
                show(cards[0], cards[1].copy(request = request), *cards.drop(2).toTypedArray(), queue = queue, events = events)
                if (request == null) press(keys)
                val lines = "${ui.draw()}".lines()
                assertEquals(height, lines.size)
                assertTrue(lines.all { widthOfText(it) <= width }, "$keys $width $height")
                press("<ESCAPE><ESCAPE><ESCAPE>")
                if (keys == "p") press("p")
            }
        }
    }
}
