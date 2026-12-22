package dawr.cli

import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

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
    private var found = { Discovery(emptyList()) }

    private var now = 10_000L
    private var env = mapOf("DAWR_OWNER" to "login-tests")

    private fun claimed(vararg args: String): String {
        val run = dawr("claim", *args)
        assertEquals(0, run.code, run.err)
        return run.out.lines().first().removePrefix("lease: ")
    }

    private fun dawr(vararg args: String): Run {
        val out = StringBuilder()
        val err = StringBuilder()
        val clock = Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC)
        val code = Cli(mapOf("DAWR_HOME" to home.toString()) + env, clock, out::appendLine, err::appendLine, listOf(Fake { found() })).run(args.toList())
        return Run(code, out.toString(), err.toString())
    }

    private fun sql(vararg statements: String) =
        DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db ->
            statements.forEach { sql -> db.createStatement().use { it.execute(sql) } }
        }

    private fun addHeldDevice() = sql(
        "INSERT INTO devices(id, kind, native_id, name, os, state, last_seen) VALUES ('android:avd:Pixel_7', 'android_emu', 'emulator-5554', 'Pixel_7', 'Android 14', 'online', 1)",
        "INSERT INTO leases(id, device_id, owner, owner_kind, purpose, granted_at, token_hash, last_activity, idle_secs) VALUES (7, 'android:avd:Pixel_7', 'login-tests', 'agent', 'login', 9280, 'HASH', 9880, 1800)",
        "INSERT INTO tickets(id, owner, owner_kind, want, created_at, token_hash, status) VALUES (14, 'api-fuzz', 'agent', '{\"platform\":\"android\"}', 9760, 'HASH', 'waiting')",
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

            Events
              TIME                 TYPE     DEVICE               LEASE  TICKET  OWNER        DETAIL
              1970-01-01 02:34:40  granted  android:avd:Pixel_7  7      -       login-tests  -

        """.trimIndent()

        assertEquals(expected, dawr("status").out)
    }

    @Test
    fun `status as JSON on an empty home has empty lists`() {
        assertEquals(Run(0, """{"devices":[],"leases":[],"queue":[],"events":[]}""" + "\n", ""), dawr("status", "--json"))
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
    fun `a ledger that cannot be opened gives one line and no stack trace`() {
        dawr("status")
        sql("PRAGMA user_version = 999")

        val run = dawr("status")

        assertEquals(1, run.code)
        assertEquals("dawr: The ledger has schema version 999, but this dawr supports up to 1. Update dawr.\n", run.err)
    }

    @Test
    fun `control characters cannot break the table`() {
        dawr("status")
        sql("INSERT INTO events(ts, type, detail) VALUES (1, 'exec', 'a' || char(10) || 'b' || char(27) || '[31mc')")

        val row = dawr("status").out.lines().single { "exec" in it }

        assertContains(row, "a b [31mc")
    }

    @Test
    fun `list finds devices and shows who holds them`() {
        dawr("status")
        addHeldDevice()
        found = { Discovery(listOf(pixel, tablet)) }

        val expected = """
            ID                   NAME     OS          STATE     LEASE  HOLDER
            android:avd:Pixel_7  Pixel_7  Android 14  online    7      login-tests
            android:avd:Tablet   Tablet   -           shutdown  -      -

        """.trimIndent()

        assertEquals(Run(0, expected, ""), dawr("list"))
    }

    @Test
    fun `list as JSON holds the lease and never its token hash`() {
        dawr("status")
        addHeldDevice()
        found = { Discovery(listOf(pixel, tablet)) }

        val expected = """{"devices":[""" +
            """{"id":"android:avd:Pixel_7","kind":"android_emu","native_id":"emulator-5554","name":"Pixel_7","os":"Android 14","state":"online",""" +
            """"lease":{"id":7,"device_id":"android:avd:Pixel_7","owner":"login-tests","owner_kind":"agent","purpose":"login","granted_at":9280,"last_activity":9880,"idle_secs":1800,"ending":false}},""" +
            """{"id":"android:avd:Tablet","kind":"android_emu","native_id":"Tablet","name":"Tablet","os":null,"state":"shutdown","lease":null}]}""" + "\n"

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
        assertEquals("""{"id":1,"device_id":"android:avd:Pixel_7","owner":"login-tests","owner_kind":"agent","purpose":"login","granted_at":10000,"last_activity":10010,"idle_secs":90,"ending":false}""" + "\n", dawr("renew", key, "--json").out)
        assertEquals("""{"id":1,"device_id":"android:avd:Pixel_7","end_reason":"released"}""" + "\n", dawr("release", key, "--json").out)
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

        """.trimIndent()
        assertEquals(Run(3, "", expected), dawr("claim"))
        assertEquals(Run(3, "", expected), dawr("claim", "--json"))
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
}
