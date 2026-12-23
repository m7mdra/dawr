package dawr.cli

import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Clock
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private const val PHONE = "android:PHONE0001"
private const val TAP = "mobile_click_on_screen_at_coordinates"

class ToolGuardTest {
    @TempDir
    lateinit var temp: Path

    private class Run(val code: Int, val out: String, val err: String)

    private val home get() = temp.resolve("home")

    private val source = object : DeviceProvider {
        override val name = "adb"
        override val kinds = setOf(DeviceKind.ANDROID_EMU, DeviceKind.ANDROID_REAL)
        override fun isAvailable() = true
        override fun discover() = Discovery(
            listOf(
                FoundDevice(PHONE, DeviceKind.ANDROID_REAL, "PHONE0001", "Phone", "Android 14", 34, DeviceState.ONLINE),
                FoundDevice("android:PHONE0002", DeviceKind.ANDROID_REAL, "10.0.0.5:5555", "Phone", "Android 14", 34, DeviceState.ONLINE),
                FoundDevice("android:avd:Pixel_7", DeviceKind.ANDROID_EMU, "emulator-5554", "Pixel_7", "Android 14", 34, DeviceState.ONLINE),
            ),
        )
        override fun isAtItsAddress(device: Device) = true
    }

    private fun dawr(vararg args: String): Run {
        val (out, err) = StringBuilder() to StringBuilder()
        val cli = Cli(mapOf("DAWR_HOME" to "$home"), Clock.systemUTC(), { out.appendLine(it) }, { err.appendLine(it) }, listOf(source), Timing(pause = Duration.ofMillis(20)))
        return Run(cli.run(args.toList()), "$out", "$err")
    }

    private fun claim(device: String = PHONE, owner: String = "holder") =
        dawr("claim", "--device", device, "--owner", owner).also { assertEquals(0, it.code, it.err) }.out.lines().first().removePrefix("lease: ")

    private fun hook(tool: String, input: String, agent: String?): Run {
        val (out, err) = StringBuilder() to StringBuilder()
        val id = agent?.let { """"agent_id":"$it",""" }.orEmpty()
        val json = """{"session_id":"s1",$id"cwd":"/work/shop-app","hook_event_name":"PreToolUse","tool_name":"$tool","tool_input":$input}"""
        return Run(guard(json.byteInputStream(), { err.appendLine(it) }, { out.appendLine(it) }, mapOf("DAWR_HOME" to "$home")), "$out", "$err")
    }

    private fun mobile(device: String, tool: String = TAP, agent: String? = null) = hook("mcp__mobile-mcp__$tool", """{"device":"$device","text":"hunter2"}""", agent)

    /** The guard learns from a key in a command which agent has the lease. */
    private fun show(lease: String, agent: String? = null) = assertEquals(0, hook("Bash", """{"command":"dawr renew $lease"}""", agent).code)

    private fun sql(query: String): List<String> = DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db ->
        db.createStatement().use { statement -> statement.executeQuery(query).use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } } }
    }

    private fun change(statement: String) = DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db -> db.createStatement().use { it.executeUpdate(statement) } }

    @Test
    fun `a tool needs a lease of the device that it names`() {
        val lease = claim()

        val blocked = mobile("PHONE0001")
        assertEquals(2, blocked.code)
        assertEquals(
            "No lease for `$TAP` on $PHONE. Run `dawr claim --device $PHONE --owner \"YOUR NAME\" --purpose \"YOUR TASK\"`, " +
                "then `dawr renew LEASE`, which shows the guard that the lease is yours. If you have its lease already, the second command is enough. Do not work around this.\n",
            blocked.err,
        )

        show(lease)
        assertEquals(0, mobile("PHONE0001").code)
        assertEquals(2, mobile("emulator-5554").code)
    }

    @Test
    fun `only the agent that used the key last may use the device`() {
        val lease = claim()
        show(lease, agent = "a1")

        assertEquals(0, mobile("PHONE0001", agent = "a1").code)
        listOf("a2", null).forEach { assertEquals(2, mobile("PHONE0001", agent = it).code, "$it") }
    }

    @Test
    fun `every name of a device counts, and no name of another one`() {
        show(claim())
        show(claim("android:avd:Pixel_7"))

        listOf("PHONE0001", "phone0001", "adb-PHONE0001-aBcDeF._adb-tls-connect._tcp", "adb-PHONE0001-aBcDeF (2)._adb-tls-connect._tcp", "emulator-5554", "Pixel_7")
            .forEach { assertEquals(0, mobile(it).code, it) }
        listOf("10.0.0.5:5555", "PHONE0002", "PHONE00011", "adb-PHONE0001-1-aBcDeF._adb-tls-connect._tcp", "adb-PHONE0002-aBcDeF._adb-tls-connect._tcp", "Phone", "")
            .forEach { assertEquals(2, mobile(it).code, it) }
    }

    /** The ledger keeps the last address of a device that is gone. */
    @Test
    fun `an address counts only for the device that is there now`() {
        show(claim("android:PHONE0002"), agent = "a1")
        show(claim("android:avd:Pixel_7"), agent = "a2")
        show(claim(), agent = "b")
        change("UPDATE devices SET state = 'offline' WHERE id IN ('android:PHONE0002', 'android:avd:Pixel_7')")
        change("UPDATE devices SET native_id = '10.0.0.5:5555' WHERE id = '$PHONE'")
        change("INSERT INTO devices(id, kind, native_id, name, state, last_seen) VALUES ('android:avd:Other', 'android_emu', 'emulator-5554', 'Other', 'online', 1)")

        assertEquals(2, mobile("10.0.0.5:5555", agent = "a1").code)
        assertEquals(2, mobile("emulator-5554", agent = "a2").code)
        assertEquals(0, mobile("10.0.0.5:5555", agent = "b").code)
        assertEquals(0, mobile("PHONE0002", agent = "a1").code)

        change("UPDATE devices SET state = 'online'")
        listOf("a1", "b").forEach { assertEquals(2, mobile("10.0.0.5:5555", agent = it).code, it) }
    }

    @Test
    fun `a call ends no lease and cancels no ticket`() {
        claim("android:avd:Pixel_7", "sleepy")
        dawr("claim", "--device", "android:avd:Pixel_7", "--owner", "late", "--queue")
        change("UPDATE leases SET last_activity = last_activity - 7200")
        change("UPDATE tickets SET created_at = created_at - 7200, waiter_seen = NULL")
        val lease = claim()
        change("UPDATE leases SET ended_at = NULL, ending_at = NULL, end_reason = NULL WHERE owner = 'sleepy'")
        change("UPDATE tickets SET status = 'waiting', lease_id = NULL WHERE owner = 'late'")
        show(lease)

        mobile("PHONE0001")
        mobile("emulator-5554")

        assertEquals(listOf("holder", "sleepy"), sql("SELECT owner FROM leases WHERE ended_at IS NULL ORDER BY owner"))
        assertEquals(listOf("waiting"), sql("SELECT status FROM tickets"))
    }

    @Test
    fun `a device that Dawr does not know is blocked`() {
        claim()

        val blocked = mobile("10.0.0.9:5555")

        assertEquals(2, blocked.code)
        assertContains(blocked.err, "No lease for `$TAP` on 10.0.0.9:5555, a device that Dawr does not know. Run `dawr list`")
    }

    @Test
    fun `every step of a batch is checked`() {
        show(claim())
        fun batch(device: String) = hook("mcp__mobile-mcp__mobile_batch_commands", """{"device":"PHONE0001","steps":[{"name":"$TAP","arguments":{"x":1}},{"name":"$TAP","arguments":{"device":"$device"}}]}""", null)

        assertEquals(0, batch("PHONE0001").code)
        assertEquals(2, batch("emulator-5554").code)
    }

    @Test
    fun `tools that use no local device pass`() {
        listOf("mcp__mobile-mcp__mobile_list_available_devices" to "{}", "mcp__mobile-mcp__mobile_release_remote_device" to """{"device":"cloud-1"}""", "Read" to """{"device":"PHONE0001"}""")
            .forEach { (tool, input) -> assertEquals(0, hook(tool, input, null).code, tool) }
        assertFalse(home.exists())
    }

    @Test
    fun `a call keeps the lease alive, and a lease that is over does not count`() {
        val lease = claim()
        show(lease)
        change("UPDATE leases SET last_activity = last_activity - 600")
        val before = sql("SELECT last_activity FROM leases").single().toLong()

        assertEquals(0, mobile("PHONE0001").code)
        assertEquals(true, sql("SELECT last_activity FROM leases").single().toLong() >= before + 600)

        change("UPDATE leases SET last_activity = last_activity - 7200")
        assertEquals(2, mobile("PHONE0001").code)

        show(claim())
        dawr("release", "--now", lease)
        assertEquals(0, mobile("PHONE0001").code)
        change("UPDATE leases SET ending_at = 1, end_reason = 'released' WHERE ended_at IS NULL")
        assertEquals(2, mobile("PHONE0001").code)
    }

    @Test
    fun `the event log keeps each tool once per lease, and blocked calls, but no arguments`() {
        show(claim(), agent = "a1")
        repeat(2) {
            mobile("PHONE0001", agent = "a1")
            mobile("PHONE0001", "mobile_type_keys", agent = "a1")
        }
        mobile("emulator-5554", agent = "a1")

        assertEquals(
            listOf("tool $PHONE $TAP", "tool $PHONE mobile_type_keys", "blocked - No lease for `$TAP` on android:avd:Pixel_7, in shop-app"),
            sql("SELECT type || ' ' || coalesce(device_id, '-') || ' ' || detail FROM events WHERE type IN ('tool', 'blocked') AND owner = 'holder' ORDER BY id"),
        )
        assertEquals(emptyList(), sql("SELECT detail FROM events WHERE detail LIKE '%hunter2%'"))
    }

    @Test
    fun `an agent that uses only tools hears who asks for its device`() {
        show(claim())
        dawr("claim", "--device", PHONE, "--owner", "asker", "--queue", "--ask", "one short test")

        assertContains(mobile("PHONE0001").out, "one short test")
    }

    @Test
    fun `without a ledger that works, a tool is blocked`() {
        assertEquals(2, mobile("PHONE0001").code)
        assertFalse(home.exists())

        home.createDirectories()
        home.resolve("ledger.db").writeText("nonsense")
        val blocked = mobile("PHONE0001")
        assertEquals(2, blocked.code)
        assertContains(blocked.err, "Dawr cannot read its ledger")
    }
}
