package dawr.cli

import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import dawr.core.HolderKey
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Clock
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RequestCommandsTest {
    @TempDir
    lateinit var temp: Path

    private class Run(val code: Int, val out: String, val err: String)

    private val home get() = temp.resolve("home")

    private val adb = object : DeviceProvider {
        override val name = "adb"
        override val kinds = setOf(DeviceKind.ANDROID_EMU)
        override fun isAvailable() = true
        override fun discover() = Discovery(
            listOf("Pixel_7", "Tablet").map { FoundDevice("android:avd:$it", DeviceKind.ANDROID_EMU, "emulator-$it", it, "Android 14", 34, DeviceState.ONLINE) },
        )
        override fun isAtItsAddress(device: Device) = true
    }

    private fun dawr(vararg args: String, out: StringBuffer = StringBuffer(), err: StringBuffer = StringBuffer()): Run {
        val cli = Cli(mapOf("DAWR_HOME" to "$home"), Clock.systemUTC(), { out.append(it + "\n") }, { err.append(it + "\n") }, listOf(adb), Timing(pause = Duration.ofMillis(20)))
        return Run(cli.run(args.toList()), "$out", "$err")
    }

    private fun claim(owner: String, device: String = "Pixel_7", vararg more: String) = dawr("claim", "--device", device, "--owner", owner, *more)

    private fun hold(owner: String = "holder", device: String = "Pixel_7") = claim(owner, device).out.lines().first().removePrefix("lease: ")

    /** Returns the ticket of the one who asks. */
    private fun ask(reason: String = "one short test"): String {
        val asked = claim("asker", "Pixel_7", "--queue", "--ask", reason)
        assertEquals(0, asked.code, asked.err)
        return asked.out.lines().first().removePrefix("ticket: ")
    }

    private fun <T> CompletableFuture<T>.result(): T = get(20, TimeUnit.SECONDS)

    private fun until(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            check(System.nanoTime() < deadline) { "never happened: $what" }
            Thread.sleep(10)
        }
    }

    private fun hook(command: String, session: String = "s1", agent: String? = null, folder: String = "/work/shop-app"): Triple<Int, String, String> {
        val (out, err) = StringBuilder() to StringBuilder()
        val id = agent?.let { """"agent_id":"$it",""" }.orEmpty()
        val input = """{"session_id":"$session",$id"cwd":"$folder","hook_event_name":"PreToolUse","tool_name":"Bash","tool_input":{"command":"$command"}}"""
        val code = guard(input.byteInputStream(), { err.appendLine(it) }, { out.appendLine(it) }, mapOf("DAWR_HOME" to "$home"))
        return Triple(code, "$out", "$err")
    }

    @Test
    fun `the holder reads who asks and why, and how to answer`() {
        val lease = hold()
        assertEquals("Nobody asks for lease 1.\n", dawr("requests", lease).out)
        ask()

        val text = """
            asker asks for android:avd:Pixel_7, which you hold with lease 1. Its reason: "one short test"
            accept: dawr release $lease    (--now also stops a running command)
            decline: dawr decline $lease "MESSAGE"
            Without an answer you keep the device.

        """.trimIndent()
        assertEquals(text, dawr("requests", lease).out)
        assertContains(dawr("requests", lease, "--json").out, """"request":{"lease_id":1,"ticket_id":1,"owner":"asker","reason":"one short test"""")
    }

    @Test
    fun `an agent that listens hears a request while its command runs`() {
        val lease = hold()
        val test = CompletableFuture.supplyAsync { dawr("exec", lease, "--", "sh", "-c", "touch '$temp/started'; while [ ! -e '$temp/stop' ]; do sleep 0.05; done") }
        until("the command starts") { temp.resolve("started").exists() }
        val listening = CompletableFuture.supplyAsync { dawr("requests", lease, "--wait") }
        Thread.sleep(200)
        assertFalse(listening.isDone)

        ask()

        assertContains(listening.get(2, TimeUnit.SECONDS).out, "asker asks for android:avd:Pixel_7")
        assertEquals(0, dawr("decline", lease, "two more minutes").code)
        assertFalse(test.isDone)
        temp.resolve("stop").toFile().createNewFile()
        assertEquals("", test.result().err)
    }

    @Test
    fun `listening ends with the lease and does not keep it`() {
        val lease = hold()
        val listening = CompletableFuture.supplyAsync { dawr("requests", lease, "--wait") }
        Thread.sleep(200)
        val used = sql("SELECT last_activity FROM leases")
        Thread.sleep(1_100)
        assertEquals(used, sql("SELECT last_activity FROM leases"))

        dawr("release", lease)

        assertEquals(0, listening.result().code)
        assertEquals("Lease 1 was released.\n", listening.result().out)
    }

    @Test
    fun `listening ends with a release that waits for a command`() {
        val lease = hold()
        val test = CompletableFuture.supplyAsync { dawr("exec", lease, "--", "sh", "-c", "touch '$temp/started'; while [ ! -e '$temp/stop' ]; do sleep 0.05; done") }
        until("the command starts") { temp.resolve("started").exists() }
        val listening = CompletableFuture.supplyAsync { dawr("requests", lease, "--wait", "--json") }
        Thread.sleep(200)

        dawr("release", lease)

        assertEquals(0 to """{"request":null}""" + "\n", listening.get(2, TimeUnit.SECONDS).let { it.code to it.out })
        assertFalse(test.isDone)
        temp.resolve("stop").toFile().createNewFile()
        test.result()
    }

    @Test
    fun `listening fails when the holder did not end the lease`() {
        listOf("'taken_over', end_message = 'need it'", "'revoked'", "'idle_expired'", "'released', end_message = 'by a person in the app'").forEach { reason ->
            val lease = hold()
            val listening = CompletableFuture.supplyAsync { dawr("requests", lease, "--wait") }
            Thread.sleep(200)

            sql("UPDATE leases SET ended_at = 1, end_reason = $reason WHERE ended_at IS NULL")

            assertEquals(7, listening.result().code, reason)
        }
        val ended = hold()
        dawr("release", ended)
        assertEquals(7, dawr("requests", ended, "--wait").code)
    }

    @Test
    fun `a no ends the wait, and the one who asked can wait on or leave`() {
        val lease = hold()
        val err = StringBuffer()
        val asker = CompletableFuture.supplyAsync { claim("asker", "Pixel_7", "--wait", "--ask", "one short test", err = err) }
        until("the request") { "asker asks" in dawr("requests", lease).out }
        until("seen") { "dawr: holder has seen the request\n" in "$err" }

        dawr("decline", lease, "two more minutes")

        assertEquals(5, asker.result().code)
        val ticket = checkNotNull(Regex("waiting with ticket (\\S+)").find(err)).groupValues[1]
        assertContains(
            "$err",
            """
            holder declined: two more minutes
            These devices are free, and you can use any of them:
              android:avd:Tablet  Tablet, Android 14
              take one: dawr cancel $ticket, then dawr claim --device ID
            Ticket 1 keeps its place for 2m.
              keep waiting: dawr wait --ticket $ticket
            """.trimIndent(),
        )

        val again = StringBuffer()
        val patient = CompletableFuture.supplyAsync { dawr("wait", "--ticket", ticket, err = again) }
        until("the answer again") { "dawr: holder declined: two more minutes\n" in "$again" }
        assertFalse(patient.isDone)
        dawr("release", lease)
        assertEquals(0, patient.result().code)
    }

    @Test
    fun `a no ends a wait for a ticket too, and says when nothing else is free`() {
        val lease = hold()
        hold(device = "Tablet")
        val ticket = ask()
        val waiting = CompletableFuture.supplyAsync { dawr("wait", "--ticket", ticket) }
        until("the wait") { sql("SELECT count(*) FROM tickets WHERE waiter_pid IS NOT NULL") == listOf("1") }

        dawr("decline", lease, "two more minutes")

        val ended = waiting.result()
        assertEquals(5, ended.code)
        assertContains(
            ended.err,
            """
            holder declined: two more minutes
            No other device that fits is free.
            Ticket 1 keeps its place for 2m.
              keep waiting: dawr wait --ticket $ticket
              leave the queue: dawr cancel $ticket
            """.trimIndent(),
        )
    }

    @Test
    fun `a no names five free devices at most`() {
        val free = (1..7).map { Device("android:$it", DeviceKind.ANDROID_REAL, "$it", "Phone\n$it", null, DeviceState.SHUTDOWN) }

        val lines = afterNo("no", HolderKey(3, "k3f9x2mq"), free).lines()

        assertEquals(listOf("  android:1  Phone 1, shutdown", "  android:5  Phone 5, shutdown", "  and 2 more in `dawr list`"), listOf(lines[2], lines[6], lines[7]))
    }

    private fun claim(owner: String, device: String, vararg more: String, err: StringBuffer) = dawr("claim", "--device", device, "--owner", owner, *more, err = err)

    @Test
    fun `a no before the first wait ends that one, and the next one goes on`() {
        val lease = hold()
        val ticket = ask()
        dawr("decline", lease, "two more minutes")

        val first = dawr("wait", "--ticket", ticket, "--timeout", "9s")
        assertEquals(5, first.code)
        assertContains(first.err, "holder declined: two more minutes\nThese devices are free")

        val next = dawr("wait", "--ticket", ticket, "--timeout", "1s")
        assertEquals(5, next.code)
        assertContains(next.err, "wait timed out: ticket 1 is at position 1. holder declined: two more minutes.")
    }

    @Test
    fun `after a no the next one that wants to ask does not wait in vain`() {
        val lease = hold()
        ask()
        dawr("decline", lease, "all day")

        val late = claim("late", "Pixel_7", "--wait", "--ask", "me too")

        assertEquals(5, late.code)
        val ticket = checkNotNull(Regex("keep waiting: dawr wait --ticket (\\S+)").find(late.err)).groupValues[1]
        assertContains(late.err, "holder declined: all day\nThese devices are free")
        assertContains(late.err, "Ticket 2 keeps its place for 2m.")
        assertContains(dawr("wait", "--ticket", ticket, "--timeout", "1s").err, "wait timed out: ticket 2 is at position 2.")
    }

    @Test
    fun `a no ends the wait of everybody who wanted to ask`() {
        val lease = hold()
        ask()
        val late = checkNotNull(Regex("ticket: (\\S+)").find(claim("late", "Pixel_7", "--queue", "--ask", "me too").out)).groupValues[1]
        dawr("decline", lease, "all day")

        val wait = dawr("wait", "--ticket", late, "--timeout", "1s")

        assertEquals(5, wait.code)
        assertContains(wait.err, "holder declined: all day\nThese devices are free")
        assertContains(wait.err, "Ticket 2 keeps its place for 2m.")
        assertContains(dawr("wait", "--ticket", late, "--timeout", "1s").err, "wait timed out: ticket 2 is at position 2.")
    }

    @Test
    fun `asking needs a reason and declining a message`() {
        val lease = hold()
        ask()

        listOf(
            arrayOf("claim", "--device", "Pixel_7", "--ask", "why"),
            arrayOf("claim", "--device", "Pixel_7", "--wait", "--ask", " "),
            arrayOf("claim", "--device", "Pixel_7", "--wait", "--ask", "x".repeat(501)),
            arrayOf("claim", "--device", "Pixel_7", "--wait", "--back", lease),
            arrayOf("decline", lease),
            arrayOf("decline", lease, " "),
            arrayOf("decline", lease, "x".repeat(501)),
        ).forEach { assertEquals(64, dawr(*it).code, it.joinToString(" ").take(60)) }
        assertContains(dawr("requests", lease).out, "one short test")
    }

    @Test
    fun `a request goes to one holder`() {
        hold()
        hold(device = "Tablet")

        val asked = dawr("claim", "--platform", "android", "--queue", "--ask", "why")

        assertEquals(64, asked.code)
        assertContains(asked.err, "android:avd:Pixel_7, android:avd:Tablet")
        assertEquals(listOf("0"), sql("SELECT count(*) FROM tickets"))
    }

    @Test
    fun `only the holder can answer`() {
        val lease = hold()
        val wrong = lease.dropLast(8) + "wrong234"
        assertEquals(4, dawr("decline", lease, "no").code)
        ask()

        assertEquals(listOf(8, 8, 8), listOf(dawr("requests", wrong), dawr("decline", wrong, "no"), dawr("release", wrong, "--now")).map { it.code })
        assertEquals(0, dawr("decline", lease, "no").code)
    }

    @Test
    fun `a second request is not sent, and the one who asks reads why`() {
        val lease = hold()
        ask()

        val second = claim("other", "Pixel_7", "--queue", "--ask", "me too")

        assertEquals(0, second.code)
        assertContains(second.err, "dawr: the holder was not asked: asker has already asked for this device")
        assertContains(dawr("requests", lease).out, "asker asks")
    }

    @Test
    fun `release --now hands over in the middle of a command`() {
        val lease = hold()
        val test = CompletableFuture.supplyAsync { dawr("exec", lease, "--", "sh", "-c", "touch '$temp/started'; sleep 60") }
        until("the command starts") { temp.resolve("started").exists() }

        assertEquals(0, dawr("release", lease, "--now").code)

        assertEquals(6, test.result().code)
        assertEquals(0, claim("next").code)
    }

    @Test
    fun `an agent that waits for its command reads the request after it`() {
        val lease = hold()
        ask()

        val test = dawr("exec", lease, "--", "sh", "-c", "exit 3")

        assertEquals(3, test.code)
        assertContains(test.err, "asker asks for android:avd:Pixel_7, which you hold with lease 1.")
        assertContains(test.err, "accept: dawr release $lease")
        assertEquals("", dawr("exec", lease, "--", "true").err)
    }

    @Test
    fun `a ledger that fails after the command does not change its exit code`() {
        val lease = hold()
        ask()
        sql("CREATE TRIGGER broken BEFORE UPDATE ON requests BEGIN SELECT RAISE(ABORT, 'broken'); END")

        assertEquals(5, dawr("exec", lease, "--", "sh", "-c", "exit 5").code)

        sql("DROP TRIGGER broken")
        assertContains(dawr("exec", lease, "--", "true").err, "asker asks for android:avd:Pixel_7")
    }

    @Test
    fun `of two agents in one session the guard tells only the holder`() {
        val lease = hold()
        assertEquals(Triple(0, "", ""), hook("dawr exec $lease -- ./gradlew test", agent = "a1"))
        ask()

        assertEquals(Triple(0, "", ""), hook("ls"))
        assertEquals(Triple(0, "", ""), hook("ls", agent = "a2"))
        assertContains(dawr("status").out, Regex("Requests\n.*\n.*asker +one short test +\\S+ +no"))

        val (code, out, err) = hook("ls", agent = "a1")
        assertEquals(0 to "", code to err)
        assertTrue(out.startsWith("""{"hookSpecificOutput":{"hookEventName":"PreToolUse","additionalContext":"asker asks for android:avd:Pixel_7"""), out)
        assertContains(dawr("status").out, Regex("Requests\n.*\n.*asker +one short test +\\S+ +yes"))
        assertEquals(Triple(0, "", ""), hook("ls", agent = "a1"))
    }

    @Test
    fun `the guard still blocks, and a blocked command delivers nothing`() {
        val lease = hold()
        ask()

        val (code, out, err) = hook("dawr exec $lease -- true; adb install app.apk")
        assertEquals(2 to "", code to out)
        assertContains(err, "dawr claim")

        assertContains(hook("dawr exec $lease -- true").second, "asker asks")
    }

    @Test
    fun `a blocked command is recorded with the name that the agent uses`() {
        val lease = hold("login-tests")
        assertEquals(2, hook("adb install app.apk", agent = "a1").first)
        hook("dawr exec $lease -- true", agent = "a1")
        repeat(2) { hook("adb -s x shell input text 7-k3f9x2mq", agent = "a1") }

        assertEquals(
            listOf("login-tests|No lease for `adb -s x shell input text ***`, in shop-app", "-|No lease for `adb install app.apk`, in shop-app"),
            sql("SELECT coalesce(owner, '-') || '|' || detail FROM events WHERE type = 'blocked' ORDER BY id DESC"),
        )
    }

    @Test
    fun `no part of a key is recorded, wherever a long command is cut`() {
        val key = hold("login-tests")
        val start = "adb -s x shell echo "

        (95..125).forEach { hook("$start$it ".padEnd(it, 'x') + " $key more words") }

        val details = sql("SELECT detail FROM events WHERE type = 'blocked'")
        assertEquals(31, details.size)
        assertEquals(emptyList(), details.filter { Regex("1-[a-z0-9]").containsMatchIn(it) })
        assertContains(hook("adb -s x shell echo $key").third, "then `dawr exec LEASE -- adb -s x shell echo $key`")
    }

    @Test
    fun `no part of a password is recorded, however a blocked command quotes it`() {
        hold("login-tests")
        listOf(
            """adb shell input text 'P@ss;hunter2'""",
            """adb shell am start --es password 'my hunter2'""",
            """adb shell login --password='two hunter2'""",
            """adb shell login --password 'it'\''s hunter2'""",
            """adb shell 'login --password my\ hunter2 --user sam'""",
            """adb shell input text "it's hunter2"""",
            """adb shell curl -u 'sam:two hunter2' https://a.b""",
            """adb shell PASS='two hunter2' run""",
            """npx expo start --android --token 'two hunter2'""",
            """adb shell "curl -u 'sam:two hunter2' x"""",
            """adb shell "curl --user 'sam:hunter2' x"""",
            """adb shell "curl -u sam:two\ hunter2 x"""",
            """adb shell curl -u'sam:two hunter2' x""",
            """adb shell "# don't stop${'\n'}login --password 'two hunter2'"""",
            """adb shell 'R="$(login --password "two hunter2" x)"'""",
        ).forEach { command -> assertEquals(2, hook(command.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")).first, command) }

        val details = sql("SELECT detail FROM events WHERE type = 'blocked'")
        assertEquals(15, details.size)
        assertEquals(emptyList(), details.filter { "hunter2" in it || "***" !in it })
    }

    @Test
    fun `a blocked command in the root folder names no folder`() {
        hold("login-tests")
        listOf("/", "").forEach { hook("adb install $it.apk", folder = it) }

        assertEquals(listOf("No lease for `adb install /.apk`", "No lease for `adb install .apk`"), sql("SELECT detail FROM events WHERE type = 'blocked' ORDER BY id"))
    }

    @Test
    fun `the guard works without a ledger and with a broken one`() {
        assertEquals(2, hook("adb install app.apk").first)
        assertFalse(home.exists())

        assertEquals(Triple(0, "", ""), hook("dawr release 7-k3f9x2mq"))
        assertFalse(home.exists())

        hold()
        home.resolve("ledger.db").toFile().writeText("nonsense")
        assertEquals(Triple(0, "", ""), hook("dawr release 7-k3f9x2mq"))
        assertEquals(2, hook("adb install app.apk").first)
    }

    @Test
    fun `after a takeover the agent is told how to ask for the device, and goes first`() {
        val lease = hold()
        val other = claim("other", "Pixel_7", "--queue").out.lines().first().removePrefix("ticket: ")
        sql(
            "UPDATE leases SET ended_at = 1, end_reason = 'taken_over', end_message = 'need it' WHERE id = 1",
            "INSERT INTO leases(device_id, owner, owner_kind, granted_at, confirmed_at, last_activity) VALUES ('android:avd:Pixel_7', 'Sam', 'human', 1, 1, 1)",
        )

        val refused = dawr("exec", lease, "--", "true")
        assertEquals(7, refused.code)
        val back = "dawr claim --device android:avd:Pixel_7 --wait --ask \"REASON\" --back $lease"
        assertContains(refused.err, "ask for it back: $back")

        val asked = claim("holder", "Pixel_7", "--queue", "--ask", "one more test", "--back", lease)
        assertEquals("position: 1", asked.out.lines()[1])
        assertContains(dawr("wait", "--ticket", other, "--timeout", "1s").err, "position 2")
        assertEquals(64, claim("holder", "Tablet", "--queue", "--back", lease).code)

        sql("UPDATE leases SET ended_at = 2, end_reason = 'released' WHERE id = 2")
        val late = claim("holder", "Pixel_7", "--queue", "--ask", "one more test", "--back", lease)
        assertEquals(0, late.code)
        assertContains(late.err, "dawr: the person has given that device back since, so this request has no priority\n")
    }

    private fun sql(vararg statements: String): List<String> =
        DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db ->
            statements.flatMap { sql ->
                db.createStatement().use { statement ->
                    if (statement.execute(sql)) statement.resultSet.use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } } else emptyList()
                }
            }
        }
}
