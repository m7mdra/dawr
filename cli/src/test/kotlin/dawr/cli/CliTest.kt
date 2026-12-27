package dawr.cli

import dawr.core.DawrHome
import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import dawr.core.Ledger
import dawr.core.grantQueue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CliTest {
    @TempDir
    lateinit var home: Path

    private data class Run(val code: Int, val out: String, val err: String)

    private class Fake(private val answer: () -> Discovery) : DeviceProvider {
        override val name = "adb"
        override val kinds = setOf(DeviceKind.ANDROID_EMU, DeviceKind.ANDROID_REAL)
        override fun isAvailable() = true
        override fun discover() = answer()
    }

    private val pixel = FoundDevice("android:avd:Pixel_7", DeviceKind.ANDROID_EMU, "emulator-5554", "Pixel_7", "Android 14", 34, DeviceState.ONLINE)
    private val tablet = FoundDevice("android:avd:Tablet", DeviceKind.ANDROID_EMU, "Tablet", "Tablet", null, null, DeviceState.SHUTDOWN)
    @Volatile private var found = { Discovery(emptyList()) }

    @Volatile private var now = 10_000L
    private var env = mapOf("DAWR_OWNER" to "login-tests")
    @Volatile private var timing = Timing(pause = Duration.ofMillis(20))

    private val clock = object : Clock() {
        override fun instant(): Instant = Instant.ofEpochSecond(now)
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId) = this
    }

    private fun claimed(vararg args: String): String {
        val run = dawr("claim", *args)
        assertEquals(0, run.code, run.err)
        return run.out.lines().first().removePrefix("lease: ")
    }

    private fun dawr(vararg args: String): Run {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = Cli(mapOf("DAWR_HOME" to home.toString()) + env, clock, out::appendLine, err::appendLine, listOf(Fake { found() }), timing).run(args.toList())
        return Run(code, out.toString(), err.toString())
    }

    private fun sql(vararg statements: String) =
        DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db ->
            statements.forEach { sql -> db.createStatement().use { it.execute(sql) } }
        }

    private fun addHeldDevice() = sql(
        "INSERT INTO devices(id, kind, native_id, name, os, state, last_seen) VALUES ('android:avd:Pixel_7', 'android_emu', 'emulator-5554', 'Pixel_7', 'Android 14', 'online', 1)",
        "INSERT INTO leases(id, device_id, owner, owner_kind, purpose, granted_at, token_hash, confirmed_at, last_activity, idle_secs) VALUES (7, 'android:avd:Pixel_7', 'login-tests', 'agent', 'login', 9280, 'HASH', 9280, 9880, 1800)",
        "INSERT INTO tickets(id, owner, owner_kind, want, waiter_seen, created_at, token_hash, status) VALUES (14, 'api-fuzz', 'agent', '{\"platform\":\"android\"}', 9990, 9760, 'HASH', 'waiting')",
        "INSERT INTO events(ts, type, device_id, lease_id, owner) VALUES (9280, 'granted', 'android:avd:Pixel_7', 7, 'login-tests')",
    )

    @Test
    fun `status on an empty home prints empty tables`() {
        val expected = """
            Devices
              none

            Leases
              none

            Queue
              none

            Requests
              none

            Events
              none

        """.trimIndent()

        assertEquals(Run(0, expected, ""), dawr("status"))
    }

    @Test
    fun `status shows the holder, the queue and the events`() {
        dawr("status")
        addHeldDevice()

        val expected = """
            Devices
              ID                   NAME     OS          STATE
              android:avd:Pixel_7  Pixel_7  Android 14  online

            Leases
              ID  DEVICE               OWNER        PURPOSE  HELD  IDLE
              7   android:avd:Pixel_7  login-tests  login    12m   2m of 30m

            Queue
              ID  OWNER     WANTS                   WAITING
              14  api-fuzz  {"platform":"android"}  4m

            Requests
              none

            Events
              TIME                 TYPE     DEVICE               LEASE  TICKET  OWNER        DETAIL
              1970-01-01 02:34:40  granted  android:avd:Pixel_7  7      -       login-tests  -

        """.trimIndent()

        assertEquals(expected, dawr("status").out)
    }

    @Test
    fun `status as JSON on an empty home has empty lists`() {
        assertEquals(Run(0, """{"devices":[],"leases":[],"queue":[],"requests":[],"events":[]}""" + "\n", ""), dawr("status", "--json"))
    }

    @Test
    fun `status never shows a token hash`() {
        dawr("status")
        addHeldDevice()

        assertFalse("HASH" in dawr("status").out)
        val json = dawr("status", "--json").out
        assertFalse("HASH" in json)
        assertContains(json, """"device_id":"android:avd:Pixel_7","owner":"login-tests"""")
    }

    @Test
    fun `an unknown command is a usage error`() {
        val run = dawr("nope")

        assertEquals(64, run.code)
        assertEquals("", run.out)
        assertContains(run.err, "nope")
    }

    @Test
    fun `an unknown option is a usage error`() {
        assertEquals(64, dawr("status", "--nope").code)
    }

    @Test
    fun `no command prints the help as a usage error`() {
        val run = dawr()

        assertEquals(64, run.code)
        assertContains(run.err, "status")
    }

    @Test
    fun `help succeeds`() {
        val run = dawr("--help")

        assertEquals(0, run.code)
        assertContains(run.out, "status")
        assertEquals("", run.err)
    }

    @Test
    fun `an argument that starts with an at sign is text`() {
        val file = Files.writeString(home.resolve("words"), "status")

        assertContains(dawr("@$file").err, "no such subcommand")
        found = { Discovery(listOf(pixel)) }
        assertEquals(0, dawr("note", claimed(), "@anna please look").code)
        assertContains(dawr("status").out, "@anna please look")
    }

    @Test
    fun `the app in a terminal does not start for an agent`() {
        for (variable in agentVariables) {
            env = mapOf(variable to "1")
            val run = dawr("ui")

            assertEquals(64, run.code)
            assertContains(run.err, "`dawr ui` is for people, and an agent opened this shell: $variable is set.")
            assertEquals(0, dawr("ui", "--help").code)
        }
    }

    @Test
    fun `a ledger that cannot be opened gives one line and no stack trace`() {
        dawr("status")
        sql("PRAGMA user_version = 999")

        val run = dawr("status")

        assertEquals(1, run.code)
        assertEquals("dawr: The ledger has schema version 999, but this dawr supports up to 2. Update dawr.\n", run.err)
    }

    @Test
    fun `control characters cannot break the table`() {
        dawr("status")
        sql("INSERT INTO events(ts, type, detail) VALUES (1, 'exec', 'a' || char(10) || 'b' || char(27) || '[31mc')")

        val row = dawr("status").out.lines().single { "exec" in it }

        assertContains(row, "a b [31mc")
    }

    @Test
    fun `people are marked, because an agent can have the same name`() {
        dawr("status")
        addHeldDevice()
        sql("UPDATE leases SET owner_kind = 'human', idle_secs = NULL", "UPDATE tickets SET owner_kind = 'human'")
        found = { Discovery(listOf(pixel)) }

        assertContains(dawr("list").out, " login-tests (person) ")
        assertEquals("Sam (person, ending)", who("Sam", "human", "ending"))
        assertContains(dawr("status").out, " login-tests (person) ")
        assertContains(dawr("status").out, " api-fuzz (person) ")
    }

    @Test
    fun `list finds devices and shows who holds them`() {
        dawr("status")
        addHeldDevice()
        sql("DELETE FROM tickets")
        found = { Discovery(listOf(pixel, tablet)) }

        val expected = """
            ID                   NAME     OS          STATE     LEASE  HOLDER       WAITING
            android:avd:Pixel_7  Pixel_7  Android 14  online    7      login-tests  -
            android:avd:Tablet   Tablet   -           shutdown  -      -            -

        """.trimIndent()

        assertEquals(Run(0, expected, ""), dawr("list"))
    }

    @Test
    fun `list as JSON holds the lease and never its token hash`() {
        dawr("status")
        addHeldDevice()
        sql("DELETE FROM tickets")
        found = { Discovery(listOf(pixel, tablet)) }

        val expected = """{"devices":[""" +
            """{"id":"android:avd:Pixel_7","kind":"android_emu","native_id":"emulator-5554","name":"Pixel_7","os":"Android 14","state":"online",""" +
            """"lease":{"id":7,"device_id":"android:avd:Pixel_7","owner":"login-tests","owner_kind":"agent","purpose":"login","granted_at":9280,"last_activity":9880,"idle_secs":1800,"expires_at":null,"ending":false,"confirmed":true,"running":false},"waiting":0},""" +
            """{"id":"android:avd:Tablet","kind":"android_emu","native_id":"Tablet","name":"Tablet","os":null,"state":"shutdown","lease":null,"waiting":0}]}""" + "\n"

        assertEquals(Run(0, expected, ""), dawr("list", "--json"))
    }

    @Test
    fun `list without devices says so`() {
        assertEquals(Run(0, "No devices found.\n", ""), dawr("list"))
        assertEquals(Run(0, """{"devices":[]}""" + "\n", ""), dawr("list", "--json"))
    }

    @Test
    fun `list still works when a source fails, with one line on stderr`() {
        found = { Discovery(listOf(pixel)) }
        dawr("list")
        found = { error("cannot connect\nto the daemon") }

        val run = dawr("list", "--json")

        assertEquals(0, run.code)
        assertContains(run.out, """"state":"online"""")
        assertEquals("dawr: adb: cannot connect to the daemon\n", run.err)
    }

    @Test
    fun `add registers a device that list then shows`() {
        assertEquals(Run(0, "Added manual:Mac mini\n", ""), dawr("add", "this-mac", "--kind", "desktop", "--name", "Mac mini"))

        assertContains(dawr("list").out, Regex("manual:Mac mini +Mac mini +- +online +- +-"))
        assertEquals(
            """{"id":"manual:Mac mini","kind":"desktop","native_id":"this-mac","name":"Mac mini","os":null,"state":"online"}""" + "\n",
            dawr("add", "this-mac", "--kind", "desktop", "--name", "Mac mini", "--json").out,
        )
    }

    @Test
    fun `add refuses a second name for the same computer`() {
        dawr("add", "this-mac", "--kind", "desktop", "--name", "Mac mini")

        val run = dawr("add", "this-mac", "--kind", "desktop", "--name", "Other")

        assertEquals(64, run.code)
        assertContains(run.err, "this-mac is already registered as manual:Mac mini.")
        assertFalse("Other" in dawr("list").out)
    }

    @Test
    fun `add refuses the kinds that Dawr finds by itself`() {
        listOf("android_emu", "android_real", "ios_sim", "ios_real").forEach { kind ->
            val run = dawr("add", "PHONE0001", "--kind", kind, "--name", "Mine")
            assertEquals(64, run.code)
            assertContains(run.err, "choose from desktop")
        }
        assertEquals("No devices found.\n", dawr("list").out)
    }

    @Test
    fun `add needs a known kind, an id and a name`() {
        fun refused(message: String, vararg args: String) {
            val run = dawr("add", *args)
            assertEquals(64, run.code)
            assertContains(run.err, message)
        }

        refused("toaster", "this-mac", "--kind", "toaster", "--name", "Mac")
        refused("missing option --kind", "this-mac", "--name", "Mac")
        refused("missing option --name", "this-mac", "--kind", "desktop")
        refused("missing argument <id>", "--kind", "desktop", "--name", "Mac")
        refused("must not be blank", "this-mac", "--kind", "desktop", "--name", " ")
        refused("must not be blank", " ", "--kind", "desktop", "--name", "Mac")
    }

    @Test
    fun `claim prints the lease, the device and how to give it back`() {
        found = { Discovery(listOf(pixel, tablet)) }

        val run = dawr("claim", "--platform", "android", "--purpose", "login")

        val key = run.out.lines().first().removePrefix("lease: ")
        assertContains(key, Regex("^1-[a-z0-9]{8}$"))
        val expected = """
            lease: $key
            device: android:avd:Pixel_7 (emulator-5554, Android 14)
            idle timeout: 30m
            use: dawr exec $key -- <command>    ("{device}" expands to emulator-5554)
            requests: dawr requests $key --wait    (as a background command, to hear when somebody else needs the device)
            release: dawr release $key

        """.trimIndent()
        assertEquals(Run(0, expected, ""), run)
        assertContains(dawr("claim").out, "device: android:avd:Tablet (Tablet, shutdown)")
    }

    @Test
    fun `claim, renew and release as JSON`() {
        found = { Discovery(listOf(pixel)) }

        val claim = dawr("claim", "--json", "--purpose", "login", "--idle", "90s").out
        val key = Regex("1-[a-z0-9]{8}").find(claim)!!.value
        now += 10

        assertEquals("""{"lease":"$key","device":{"id":"android:avd:Pixel_7","kind":"android_emu","native_id":"emulator-5554","name":"Pixel_7","os":"Android 14","state":"online"},"idle_secs":90}""" + "\n", claim)
        assertEquals("""{"id":1,"device_id":"android:avd:Pixel_7","owner":"login-tests","owner_kind":"agent","purpose":"login","granted_at":10000,"last_activity":10010,"idle_secs":90,"expires_at":null,"ending":false,"confirmed":true,"running":false}""" + "\n", dawr("renew", key, "--json").out)
        assertEquals("""{"id":1,"device_id":"android:avd:Pixel_7","end_reason":"released","ending":false}""" + "\n", dawr("release", key, "--json").out)
    }

    @Test
    fun `renew and release say what they did`() {
        found = { Discovery(listOf(pixel)) }
        val key = claimed("--idle", "2h")

        assertEquals(Run(0, "Renewed lease 1. It expires after 2h without activity.\n", ""), dawr("renew", key))
        assertEquals(Run(0, "Released lease 1. android:avd:Pixel_7 is free.\n", ""), dawr("release", key))
    }

    @Test
    fun `a busy claim exits 3 and names the holder on stderr`() {
        found = { Discovery(listOf(pixel)) }
        claimed()
        now += 720

        val expected = """
            busy: no free device matches.
              android:avd:Pixel_7  held by login-tests for 12m, idle expiry in 18m
            queue: run `dawr claim --wait`, or `dawr claim --queue` and then
                   `dawr wait --ticket N` as a background command
            ask: run `dawr claim --device ID --wait --ask "REASON"` to ask the holder for its device

        """.trimIndent()
        assertEquals(Run(3, "", expected), dawr("claim"))
        assertEquals(Run(3, "", expected), dawr("claim", "--json"))
    }

    @Test
    fun `a busy claim and the list show how many wait`() {
        found = { Discovery(listOf(pixel)) }
        claimed()
        repeat(2) { dawr("claim", "--queue") }

        val busy = dawr("claim")

        assertEquals(3, busy.code)
        assertContains(busy.err, "android:avd:Pixel_7  held by login-tests for 0s, idle expiry in 30m, 2 waiting\n")
        assertContains(dawr("list").out, Regex("HOLDER +WAITING\n.* login-tests +2\n"))
        assertContains(dawr("list", "--json").out, "\"waiting\":2")
    }

    @Test
    fun `a busy claim is recorded, and a repeated one only once`() {
        found = { Discovery(listOf(pixel)) }
        claimed()

        repeat(3) { dawr("claim", "--owner", "late", "--purpose", "smoke test") }
        dawr("claim", "--owner", "other")

        val busy = dawr("status").out.lines().filter { " busy " in it }.map { it.substringAfter(" busy ").trim().replace(Regex(" {2,}"), " | ") }
        assertEquals(listOf("android:avd:Pixel_7 | - | - | other | held by login-tests", "android:avd:Pixel_7 | - | - | late | smoke test, held by login-tests"), busy)
    }

    @Test
    fun `a claim without a match exits 4 and says why`() {
        val offline = pixel.copy(id = "android:avd:Old", name = "Old", nativeId = "emulator-5556", state = DeviceState.OFFLINE)
        found = { Discovery(listOf(offline)) }

        assertEquals(Run(4, "", "no match: these devices match, but cannot be used now.\n  android:avd:Old  offline\n"), dawr("claim"))
        assertEquals(Run(4, "", "no match: no device fits the filters. Run `dawr list` to see the devices.\n"), dawr("claim", "--min-os", "99"))
        assertEquals(Run(4, "", "no match: this machine has no tool that finds ios devices.\n"), dawr("claim", "--platform", "ios"))
    }

    @Test
    fun `a device that only an older look found cannot be claimed, whatever the clock says`() {
        listOf(0L, 10L, -3_600L).forEach { shift ->
            found = { Discovery(listOf(pixel)) }
            dawr("list")
            now += shift
            found = { error("cannot connect") }

            val run = dawr("claim")

            assertEquals(4, run.code, "clock moved by $shift")
            assertEquals("dawr: adb: cannot connect\nno match: these devices match, but cannot be used now.\n  android:avd:Pixel_7  did not answer\n", run.err)
        }
    }

    @Test
    fun `renew and release need the suffix`() {
        found = { Discovery(listOf(pixel)) }
        val key = claimed()

        listOf("renew", "release").forEach { command ->
            assertEquals(Run(8, "", "Not the holder of lease 1: the suffix is missing.\n"), dawr(command, "1"))
            assertEquals(Run(8, "", "Not the holder of lease 1: the suffix is wrong.\n"), dawr(command, "1-wrong234"))
            assertEquals(Run(7, "", "There is no lease 99.\n"), dawr(command, "99-wrong234"))
            assertEquals(64, dawr(command, "nonsense").code)
            assertEquals(64, dawr(command).code)
        }
        assertEquals(0, dawr("release", key).code)
        assertEquals(Run(7, "", "Lease 1 has ended: released.\n"), dawr("release", key))
    }

    @Test
    fun `every command ends idle leases first`() {
        listOf(listOf("status"), listOf("list"), listOf("add", "this-mac", "--kind", "desktop", "--name", "Mac")).forEach { command ->
            found = { Discovery(listOf(pixel)) }
            claimed("--idle", "60s", "--device", "Pixel_7")
            now += 60
            assertEquals(0, dawr(*command.toTypedArray()).code)
            sql("UPDATE leases SET purpose = 'open' WHERE ended_at IS NULL")
            assertFalse("open" in dawr("status").out, "$command")
        }
        assertContains(dawr("status").out, "idle_expired")
    }

    @Test
    fun `the secret is in no other output and in no file`() {
        found = { Discovery(listOf(pixel)) }
        val secret = claimed("--purpose", "login").substringAfter('-')

        listOf(listOf("list"), listOf("list", "--json"), listOf("status"), listOf("status", "--json"), listOf("claim"), listOf("renew", "1"), listOf("renew", "1-$secret")).forEach {
            val run = dawr(*it.toTypedArray())
            assertFalse(secret in run.out + run.err, "$it")
        }
        home.toFile().walk().filter { it.isFile }.forEach { assertFalse(secret in it.readText(Charsets.ISO_8859_1), it.name) }
    }

    @Test
    fun `the owner and the idle timeout have defaults from the environment`() {
        found = { Discovery(listOf(pixel, tablet)) }
        env = mapOf("DAWR_OWNER" to "api-fuzz", "DAWR_IDLE_SECS" to "5")
        assertContains(dawr("claim").out, "idle timeout: 5s")
        env = mapOf("DAWR_OWNER" to " ")
        dawr("claim", "--owner", " ")

        assertEquals(listOf("api-fuzz", System.getProperty("user.name")), Regex("\"owner\":\"([^\"]*)\",\"owner_kind").findAll(dawr("status", "--json").out).map { it.groupValues[1] }.toList())

        env = mapOf("DAWR_IDLE_SECS" to "soon")
        val run = dawr("claim")
        assertEquals(64, run.code)
        assertContains(run.err, "DAWR_IDLE_SECS")
    }

    @Test
    fun `claim refuses filters that make no sense`() {
        listOf(
            listOf("--platform", "windows"), listOf("--kind", "toaster"), listOf("--min-os", "x"), listOf("--device", " "),
            listOf("--idle", "0s"), listOf("--idle", "30"), listOf("--idle", "-5m"), listOf("--idle", "99999999999999999999h"), listOf("--idle", "9999999999999999h"),
        ).forEach { args ->
            val run = dawr("claim", *args.toTypedArray())
            assertEquals(64, run.code, "$args")
            assertContains(run.err, args.first())
        }
    }

    private fun <T> together(vararg runs: () -> T): List<Future<T>> =
        Executors.newFixedThreadPool(runs.size).let { pool -> runs.map { pool.submit(Callable(it)) }.also { pool.shutdown() } }

    private fun <T> Future<T>.soon(): T = get(10, TimeUnit.SECONDS)

    private fun queued(vararg args: String): String {
        val run = dawr("claim", "--queue", *args)
        assertEquals(0, run.code, run.err)
        return run.out.lines().first().removePrefix("ticket: ")
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            assertTrue(System.nanoTime() < deadline, "too slow")
            Thread.sleep(10)
        }
    }

    @Test
    fun `claim --queue prints a ticket when every match is held`() {
        found = { Discovery(listOf(pixel)) }
        claimed()

        val run = dawr("claim", "--queue")

        val key = run.out.lines().first().removePrefix("ticket: ")
        assertContains(key, Regex("^1-[a-z0-9]{8}$"))
        val expected = """
            ticket: $key
            position: 1
            wait: dawr wait --ticket $key
            cancel: dawr cancel $key
            expires: after 2m without a running `dawr wait`

        """.trimIndent()
        assertEquals(Run(0, expected, ""), run)
        assertContains(dawr("claim", "--queue", "--json").out, Regex("""^\{"ticket":"2-[a-z0-9]{8}","position":2}\n$"""))
    }

    @Test
    fun `claim --queue and --wait take a free device at once`() {
        found = { Discovery(listOf(pixel, tablet)) }

        assertContains(dawr("claim", "--queue").out, Regex("^lease: 1-"))
        val run = dawr("claim", "--wait")

        assertContains(run.out, Regex("^lease: 2-"))
        assertEquals("", run.err)
        assertContains(dawr("status").out, "Queue\n  none")
    }

    @Test
    fun `claim does not queue without a match, or with both flags`() {
        assertEquals(4, dawr("claim", "--queue").code)
        assertEquals(4, dawr("claim", "--wait").code)
        val both = dawr("claim", "--queue", "--wait")

        assertEquals(64, both.code)
        assertContains(both.err, "--wait")
        assertContains(dawr("status").out, "Queue\n  none")
    }

    @Test
    fun `wait gets the device when it is released, one ticket after the other`() {
        found = { Discovery(listOf(pixel)) }
        val holder = claimed()
        val first = queued("--owner", "first")
        val second = queued("--owner", "second", "--idle", "2h")
        val (one, two) = together({ dawr("wait", "--ticket", first) }, { dawr("wait", "--ticket", second) })
        Thread.sleep(200)
        assertFalse(one.isDone || two.isDone)

        dawr("release", holder)
        val lease = one.soon()
        Thread.sleep(200)
        assertFalse(two.isDone)
        val key = lease.out.lines().first().removePrefix("lease: ")
        dawr("release", key)

        val expected = """
            lease: $key
            device: android:avd:Pixel_7 (emulator-5554, Android 14)
            idle timeout: 30m
            use: dawr exec $key -- <command>    ("{device}" expands to emulator-5554)
            requests: dawr requests $key --wait    (as a background command, to hear when somebody else needs the device)
            release: dawr release $key

        """.trimIndent()
        assertEquals(Run(0, expected, ""), lease)
        assertContains(two.soon().out, "idle timeout: 2h")
    }

    @Test
    fun `claim --wait prints its ticket on stderr and the lease on stdout`() {
        found = { Discovery(listOf(pixel)) }
        val holder = claimed()
        val (waiting) = together({ dawr("claim", "--wait", "--json") })
        waitUntil { "queued" in dawr("status").out }

        dawr("release", holder)

        val run = waiting.soon()
        assertContains(run.out, Regex("""^\{"lease":"2-[a-z0-9]{8}","device":\{"""))
        assertContains(run.err, Regex("^dawr: waiting with ticket 1-[a-z0-9]{8} at position 1\n$"))
    }

    @Test
    fun `wait stops after its timeout and keeps the ticket`() {
        found = { Discovery(listOf(pixel)) }
        claimed()
        val ticket = queued()

        val run = dawr("wait", "--ticket", ticket, "--timeout", "1s")

        assertEquals(Run(5, "", "wait timed out: ticket 1 is at position 1. Run the same command within 2m to keep the place.\n"), run)
        assertContains(dawr("status").out, "Queue\n  ID")
        assertEquals(64, dawr("wait", "--ticket", ticket, "--timeout", "50").code)
    }

    @Test
    fun `wait and cancel need the ticket's suffix`() {
        found = { Discovery(listOf(pixel)) }
        claimed()
        val ticket = queued()

        listOf(arrayOf("wait", "--ticket"), arrayOf("cancel")).forEach { command ->
            assertEquals(Run(8, "", "Not the holder of ticket 1: the suffix is missing.\n"), dawr(*command, "1"))
            assertEquals(Run(8, "", "Not the holder of ticket 1: the suffix is wrong.\n"), dawr(*command, "1-wrong234"))
            assertEquals(Run(7, "", "There is no ticket 9.\n"), dawr(*command, "9-wrong234"))
            assertEquals(64, dawr(*command, "nonsense").code)
        }
        assertEquals(64, dawr("wait").code)
        assertEquals(Run(0, "Cancelled ticket 1.\n", ""), dawr("cancel", ticket))
        assertEquals(Run(7, "", "Ticket 1 was cancelled: by its owner.\n"), dawr("wait", "--ticket", ticket))
        assertEquals("""{"id":2,"status":"cancelled"}""" + "\n", dawr("cancel", queued(), "--json").out)
    }

    @Test
    fun `a wait ends when its ticket is cancelled`() {
        found = { Discovery(listOf(pixel)) }
        claimed()
        val ticket = queued()
        val (waiting) = together({ dawr("wait", "--ticket", ticket) })
        Thread.sleep(100)

        dawr("cancel", ticket)

        assertEquals(7, waiting.soon().code)
    }

    @Test
    fun `a wait goes on when a source fails, and says so once`() {
        found = { Discovery(listOf(pixel)) }
        val holder = claimed()
        val ticket = queued()
        found = { error("cannot connect") }
        val (waiting) = together({ dawr("wait", "--ticket", ticket) })
        Thread.sleep(100)

        dawr("release", holder)
        Thread.sleep(200)
        assertFalse(waiting.isDone)
        found = { Discovery(listOf(pixel)) }
        dawr("list")

        assertEquals(0 to "dawr: adb: cannot connect\n", waiting.soon().let { it.code to it.err })
    }

    private val gates = CopyOnWriteArrayList<CountDownLatch>()

    /** Opens at the end of the test at the latest, so a failed test does not leave a thread behind. */
    private fun gate() = CountDownLatch(1).also { gates += it }

    @AfterEach
    fun openGates() = gates.forEach { it.countDown() }

    private val never = Duration.ofDays(1)
    private val often = Duration.ofMillis(100)

    private fun onlyLooks(first: Duration = never, others: Duration = never) {
        timing = Timing(pause = Duration.ofMillis(20), firstLooksEvery = first, othersLookEvery = others)
    }

    @Test
    fun `a wait looks again when a lease ends`() {
        onlyLooks()
        found = { Discovery(listOf(pixel)) }
        val holder = claimed()
        val ticket = queued()
        val (waiting) = together({ dawr("wait", "--ticket", ticket) })
        Thread.sleep(300)

        dawr("release", holder)

        assertEquals(0, waiting.soon().code)
    }

    @Test
    fun `a lease that ends during a look leads to another look`() {
        onlyLooks()
        found = { Discovery(listOf(pixel)) }
        val holder = claimed()
        val ticket = queued()
        val inLook = gate()
        val goOn = gate()
        found = { inLook.countDown(); goOn.await(); found = { Discovery(listOf(pixel)) }; Discovery(emptyList()) }
        val (waiting) = together({ dawr("wait", "--ticket", ticket) })
        inLook.await()

        dawr("release", holder)
        Thread.sleep(100)
        goOn.countDown()

        assertEquals(0, waiting.soon().code)
    }

    @Test
    fun `the first wait finds a device that comes back later`() {
        onlyLooks(first = often)
        found = { Discovery(listOf(pixel)) }
        val holder = claimed()
        val ticket = queued()
        found = { error("cannot connect") }
        val (waiting) = together({ dawr("wait", "--ticket", ticket) })
        dawr("release", holder)
        Thread.sleep(300)

        found = { Discovery(listOf(pixel)) }

        assertEquals(0, waiting.soon().code)
    }

    @Test
    fun `a later wait finds a device that the first one does not want`() {
        onlyLooks(others = often)
        found = { Discovery(listOf(pixel, tablet)) }
        val holder = claimed("--device", "Pixel")
        claimed("--device", "Tablet")
        val first = queued("--device", "Tablet")
        val second = queued("--device", "Pixel")
        found = { error("cannot connect") }
        val (one, two) = together({ dawr("wait", "--ticket", first) }, { dawr("wait", "--ticket", second) })
        dawr("release", holder)
        Thread.sleep(300)

        found = { Discovery(listOf(pixel, tablet)) }

        assertEquals(0, two.soon().code)
        assertFalse(one.isDone)
        dawr("cancel", first)
        one.soon()
    }

    @Test
    fun `a wait goes on after another look blocked it for too long, and says so once`() {
        found = { Discovery(listOf(pixel)) }
        val holder = claimed()
        val ticket = queued()
        val inLook = gate()
        val goOn = gate()
        found = { inLook.countDown(); goOn.await(); Discovery(listOf(pixel)) }
        val (list) = together({ dawr("list") })
        inLook.await()
        timing = Timing(pause = Duration.ofMillis(20), firstLooksEvery = Duration.ofMillis(20), lookPatience = Duration.ofMillis(100))
        val (waiting) = together({ dawr("wait", "--ticket", ticket) })
        Thread.sleep(500)
        assertFalse(waiting.isDone)

        goOn.countDown()
        list.soon()
        dawr("release", holder)

        val run = waiting.soon()
        assertEquals(0, run.code)
        assertEquals(1, run.err.lines().count { "Another dawr process has been looking" in it }, run.err)
    }

    @Test
    fun `a look of another process does not hold up the timeout, and is no problem to report`() {
        found = { Discovery(listOf(pixel)) }
        claimed()
        val ticket = queued()
        val inLook = gate()
        val goOn = gate()
        found = { inLook.countDown(); goOn.await(); Discovery(listOf(pixel)) }
        val (list) = together({ dawr("list") })
        inLook.await()

        val start = System.nanoTime()
        val behindAnotherLook = dawr("wait", "--ticket", ticket, "--timeout", "1s")
        val took = Duration.ofNanos(System.nanoTime() - start)

        assertEquals(Run(5, "", "wait timed out: ticket 1 is at position 1. Run the same command within 2m to keep the place.\n"), behindAnotherLook)
        assertTrue(took < Duration.ofSeconds(3), "$took")
        goOn.countDown()
        list.soon()
    }

    @Test
    fun `timed waits get a free device even when each look takes longer than the timeout`() {
        found = { Discovery(listOf(pixel)) }
        val holder = claimed()
        val ticket = queued()
        dawr("release", holder)
        val inLook = gate()
        val goOn = gate()
        found = { inLook.countDown(); goOn.await(); Discovery(listOf(pixel)) }
        val (waiting) = together({ dawr("wait", "--ticket", ticket, "--timeout", "1s") })
        inLook.await()

        Thread.sleep(1_500)
        assertFalse(waiting.isDone)
        goOn.countDown()

        assertEquals(0, waiting.soon().code)
    }

    @Test
    fun `a timed wait finishes the look that it runs, and starts no other one`() {
        found = { Discovery(listOf(pixel)) }
        claimed()
        val ticket = queued()
        val looks = AtomicInteger()
        val goOn = gate()
        found = { looks.incrementAndGet(); goOn.await(); Discovery(listOf(pixel)) }
        onlyLooks(first = Duration.ofMillis(1))
        val (waiting) = together({ dawr("wait", "--ticket", ticket, "--timeout", "1s") })

        Thread.sleep(1_500)
        assertFalse(waiting.isDone)
        goOn.countDown()

        assertEquals(Run(5, "", "wait timed out: ticket 1 is at position 1. Run the same command within 2m to keep the place.\n"), waiting.soon())
        assertEquals(1, looks.get())
    }

    @Test
    fun `a wait is seen and collects its lease while its look is slow`() {
        found = { Discovery(listOf(pixel)) }
        val holder = claimed()
        val ticket = queued()
        val inLook = gate()
        found = { inLook.countDown(); gate().await(); error("never") }
        val (waiting) = together({ dawr("wait", "--ticket", ticket) })
        inLook.await()

        now += 100
        waitUntil { seenAt() == now }
        now += 100
        waitUntil { seenAt() == now }
        dawr("release", holder)
        Ledger.open(DawrHome(home)).use { it.grantQueue(setOf(pixel.id), now) }

        assertEquals(0, waiting.soon().code)
    }

    private fun seenAt() = DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db ->
        db.createStatement().use { it.executeQuery("SELECT waiter_seen FROM tickets").getLong(1) }
    }

    @Test
    fun `a lease that was not collected is shown as such, and no output has a ticket's secret`() {
        found = { Discovery(listOf(pixel)) }
        val holder = claimed()
        val secret = queued("--owner", "api-fuzz").substringAfter('-')
        dawr("release", holder)
        now += 30

        assertContains(dawr("list").out, "api-fuzz (not collected)")
        now += 12
        assertContains(dawr("status").out, Regex("api-fuzz +- +12s +not collected"))
        assertContains(dawr("status", "--json").out, """"confirmed":false""")
        assertContains(dawr("claim").err, "  android:avd:Pixel_7  granted to api-fuzz 12s ago, not collected yet\n")
        listOf(listOf("list"), listOf("list", "--json"), listOf("status"), listOf("status", "--json"), listOf("claim"), listOf("wait", "--ticket", "1")).forEach {
            val run = dawr(*it.toTypedArray())
            assertFalse(secret in run.out + run.err, "$it")
        }
        home.toFile().walk().filter { it.isFile }.forEach { assertFalse(secret in it.readText(Charsets.ISO_8859_1), it.name) }
    }
}
