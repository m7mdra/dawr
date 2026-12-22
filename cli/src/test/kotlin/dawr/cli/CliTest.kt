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

    private fun dawr(vararg args: String): Run {
        val out = StringBuilder()
        val err = StringBuilder()
        val clock = Clock.fixed(Instant.ofEpochSecond(10_000), ZoneOffset.UTC)
        val code = Cli(mapOf("DAWR_HOME" to home.toString()), clock, out::appendLine, err::appendLine, listOf(Fake { found() })).run(args.toList())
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
}
