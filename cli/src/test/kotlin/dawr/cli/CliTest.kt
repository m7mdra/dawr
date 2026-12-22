package dawr.cli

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

    private fun dawr(vararg args: String): Run {
        val out = StringBuilder()
        val err = StringBuilder()
        val clock = Clock.fixed(Instant.ofEpochSecond(10_000), ZoneOffset.UTC)
        val code = Cli(mapOf("DAWR_HOME" to home.toString()), clock, out::appendLine, err::appendLine).run(args.toList())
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
}
