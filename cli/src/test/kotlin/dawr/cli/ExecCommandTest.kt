package dawr.cli

import dawr.core.DawrHome
import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import dawr.core.HolderKey
import dawr.core.Ledger
import dawr.core.ProcessControl
import dawr.core.ProcessRef
import dawr.core.processControl
import dawr.core.revoke
import dawr.core.takeOver
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@DisabledOnOs(OS.WINDOWS)
class ExecCommandTest {
    @TempDir
    lateinit var temp: Path

    private data class Run(val code: Int, val out: String, val err: String)

    private val udid = "AAAAAAAA-0000-4000-8000-000000000001"
    private val pixel = FoundDevice("android:avd:Pixel_7", DeviceKind.ANDROID_EMU, "emulator-5554", "Pixel_7", "Android 14", 34, DeviceState.ONLINE)
    private val phone = FoundDevice("android:PHONE0001", DeviceKind.ANDROID_REAL, "PHONE0001", "SM-G991B", "Android 14", 34, DeviceState.ONLINE)

    private val iPhone = FoundDevice("ios:$udid", DeviceKind.IOS_SIM, udid, "iPhone 17", "iOS 27", 27, DeviceState.ONLINE)

    @Volatile private var found = listOf(pixel, phone)
    @Volatile private var now = 10_000L
    @Volatile private var looks = 0
    @Volatile private var problems = emptyList<String>()
    @Volatile private var unanswered = emptySet<String>()

    private val adb = object : DeviceProvider {
        override val name = "adb"
        override val kinds = setOf(DeviceKind.ANDROID_EMU, DeviceKind.ANDROID_REAL)
        override fun isAvailable() = true
        override fun discover() = Discovery(found.filter { it.kind in kinds }, problems, unanswered).also { looks++ }
        override fun isAtItsAddress(device: Device) = found.any { it.id == device.id && it.nativeId == device.nativeId && it.state == DeviceState.ONLINE }
        override fun clear(device: Device, since: Instant) = listOf("monkey").also { cleared += "${device.id} since ${since.epochSecond}" }
    }

    @Volatile private var cleared = emptyList<String>()

    private val simctl = object : DeviceProvider {
        override val name = "simctl"
        override val kinds = setOf(DeviceKind.IOS_SIM)
        override fun isAvailable() = true
        override fun discover() = Discovery(found.filter { it.kind in kinds })
    }

    private val clock = object : Clock() {
        override fun instant(): Instant = Instant.ofEpochSecond(now)
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId) = this
    }

    private lateinit var lease: String

    private fun dawr(vararg args: String): Run {
        val out = StringBuffer()
        val err = StringBuffer()
        val env = System.getenv() + mapOf("DAWR_HOME" to "$home", "DAWR_OWNER" to "tests")
        val code = Cli(env, clock, { out.append(it + "\n") }, { err.append(it + "\n") }, listOf(adb, simctl), Timing(pause = Duration.ofMillis(20))).run(args.toList())
        return Run(code, out.toString(), err.toString())
    }

    private val home get() = temp.resolve("home")

    private fun exec(vararg args: String) = dawr("exec", lease, *args)

    private fun sh(script: String) = arrayOf("--", "sh", "-c", "cd '$temp'; $script")

    private fun inBackground(vararg args: String): CompletableFuture<Run> = CompletableFuture.supplyAsync { exec(*args) }

    private fun CompletableFuture<Run>.result(): Run = get(20, TimeUnit.SECONDS)

    private fun waitForFile(name: String): String {
        repeat(500) {
            val file = temp.resolve(name)
            if (file.exists() && file.readText().endsWith("\n")) return file.readText().trim()
            Thread.sleep(10)
        }
        error("no $name")
    }

    /** Java also counts a process that has ended and waits for its parent to notice. */
    private fun runs(pid: String): Boolean {
        val state = ProcessBuilder("ps", "-o", "stat=", "-p", pid).start().inputReader().readText().trim()
        return state.isNotEmpty() && !state.startsWith("Z")
    }

    private fun leaseState() = Regex("Leases\n.*\n(.*)").find(dawr("status").out)?.groupValues?.get(1)?.trim()?.ifEmpty { null }?.split(Regex(" {2,}"))?.last()

    @BeforeEach
    fun claim() {
        val run = dawr("claim", "--device", "Pixel", "--idle", "60s")
        lease = run.out.lines().first().removePrefix("lease: ")
        assertContains(run.out, "use: dawr exec $lease -- <command>    (\"{device}\" expands to emulator-5554)\n")
        looks = 0
    }

    @Test
    fun `the command knows its device, and its exit code comes back`() {
        val run = exec("--", "sh", "-c", "echo \"\$1 \$DAWR_LEASE \$DAWR_DEVICE \$ANDROID_SERIAL \${DAWR_UDID-none}\" > '$temp/out'; exit 3", "sh", "id={device}")

        assertEquals(Run(3, "", ""), run)
        assertEquals("id=emulator-5554 1 android:avd:Pixel_7 emulator-5554 none", waitForFile("out"))
        assertEquals(0, looks)
        assertContains(dawr("status").out, Regex("exec_ended .* exit 3 \\(\\d+s\\) sh -c .*\n"))
    }

    @Test
    fun `an iOS device is given by its UDID`() {
        found = listOf(iPhone)
        lease = dawr("claim", "--platform", "ios").out.lines().first().removePrefix("lease: ")

        assertEquals(0, exec(*sh("echo \"\$DAWR_UDID\" > out")).code)

        assertEquals(iPhone.nativeId, waitForFile("out"))
    }

    @Test
    fun `everything after the dashes belongs to the command`() {
        val run = exec("--", "sh", "-c", "for a in \"\$@\"; do echo \"[\$a]\"; done > '$temp/out'", "sh", "@file", "--max", "--", "--help", "", "a  b")

        assertEquals(Run(0, "", ""), run)
        assertEquals("[@file]\n[--max]\n[--]\n[--help]\n[]\n[a  b]", waitForFile("out"))
    }

    @Test
    fun `without the suffix nothing runs`() {
        val touch = sh("touch ran")

        assertEquals(8, dawr("exec", "1-wrong234", *touch).code)
        assertEquals(8, dawr("exec", "1", *touch).code)
        assertEquals(7, dawr("exec", "9-wrong234", *touch).code)
        dawr("release", lease)
        assertEquals(7, exec(*touch).code)
        assertFalse(temp.resolve("ran").exists())
    }

    @Test
    fun `a command that names another device does not run`() {
        val named = exec(*sh("touch ran; adb -s PHONE0001 install app.apk"))
        val chosen = exec("--", "adb", "-d", "install", "app.apk")

        assertEquals(Run(64, "", "PHONE0001 is android:PHONE0001, which this lease does not cover.\n"), named)
        assertEquals(64, chosen.code)
        assertFalse(temp.resolve("ran").exists())
    }

    @Test
    fun `a command that is missing gives 127 and the lease stays`() {
        val run = exec("--", "no-such-tool")

        assertEquals(Run(127, "", "Cannot run no-such-tool: there is no such command.\n"), run)
        assertEquals("0s of 1m", leaseState())
        assertEquals(64, exec().code)
    }

    @Test
    fun `a lease does not end while its command runs, and idles from its end`() {
        val run = inBackground(*sh("echo \$\$ > pid; while [ ! -e stop ]; do sleep 0.05; done"))
        waitForFile("pid")

        now += 1_000_000
        assertEquals("running", leaseState())
        assertContains(dawr("claim", "--device", "Pixel").err, "held by tests for 277h 46m, running a command\n")
        Files.createFile(temp.resolve("stop"))

        assertEquals(0, run.result().code)
        now += 59
        assertEquals("59s of 1m", leaseState())
        now += 1
        assertEquals(null, leaseState())
    }

    @Test
    fun `a running command keeps the last activity fresh`() {
        val run = inBackground(*sh("echo \$\$ > pid; while [ ! -e stop ]; do sleep 0.05; done"))
        waitForFile("pid")
        now += 500
        Thread.sleep(600)

        assertContains(dawr("status", "--json").out, "\"last_activity\":10500,")
        Files.createFile(temp.resolve("stop"))
        run.result()
    }

    @Test
    fun `no part of a login is recorded`() {
        listOf("sam:hunter2", "sam:two hunter2", "sam:it hunter2").forEach { login ->
            assertEquals(0, exec(*sh("true curl -u '$login' x")).code)
            assertEquals(0, exec(*sh("true"), "curl", "--user", login).code)
            assertEquals(0, exec(*sh("# don't stop\ntrue login --password '$login'")).code)
        }

        val events = dawr("status", "--json").out
        assertContains(events, "sam:***")
        assertFalse("hunter2" in events)
    }

    @Test
    fun `a command that passes the limit is stopped and the lease stays`() {
        val run = exec("--max", "1s", *sh("echo \$\$ > pid; sleep 50"))

        assertEquals(Run(9, "", "dawr: stopped the command after 1s (--max). Lease 1 is still yours.\n"), run)
        assertFalse(runs(waitForFile("pid")))
        assertEquals("0s of 1m", leaseState())
        assertContains(dawr("status").out, Regex("exec_ended .* stopped after 1s \\(--max\\) \\(\\d+s\\) .*\n"))
    }

    @Test
    fun `a child in its own process group stops with the command`() {
        val run = exec("--max", "1s", *sh("perl -e 'setpgrp(0, 0); open F, q(>pid); print F qq(\$\$\\n); close F; sleep 50'; echo after"))

        assertEquals(9, run.code)
        assertFalse(runs(waitForFile("pid")))
    }

    @Test
    fun `a revoked lease stops its command and says why`() {
        val run = inBackground(*sh("echo \$\$ > pid; sleep 50"))
        val pid = waitForFile("pid")

        Ledger.open(DawrHome.resolve(mapOf("DAWR_HOME" to "$home"))).use { it.revoke(1, "I need the phone", now) }

        assertEquals(Run(6, "", "dawr: stopped the command, because lease 1 was lost: revoked, I need the phone\n"), run.result())
        assertFalse(runs(pid))
        assertEquals(null, leaseState())
    }

    @Test
    fun `only a command that was stopped takes what it left on the device with it`() {
        exec(*sh("exit 3"))
        assertEquals(emptyList(), cleared)

        now += 5
        exec("--max", "1s", *sh("sleep 50"))
        assertEquals(listOf("android:avd:Pixel_7 since 10005"), cleared)

        dawr("release", lease)
        assertEquals("android:avd:Pixel_7 since 10000", cleared.last())
        assertContains(dawr("status").out, Regex("cleared .* monkey\n"))
    }

    @Test
    fun `an agent and its script write notes, also after a release that waits for the command`() {
        val claimed = now
        now += 5
        assertEquals(Run(0, "Noted.\n", ""), dawr("note", lease, "suite 3 of 12,\n2 failed"))
        assertContains(dawr("status").out, Regex("note +android:avd:Pixel_7 +1 +- +tests +suite 3 of 12, 2 failed\n"))
        val used = dawr("status", "--json").out.substringAfter("\"last_activity\":").substringBefore(',')

        val run = inBackground(*sh("echo \$\$ > pid; while [ ! -e stop ]; do sleep 0.05; done"))
        waitForFile("pid")
        dawr("release", lease)
        assertEquals("""{"lease_id":1,"note":"last suite"}""" + "\n", dawr("note", lease, "last suite", "--json").out)
        temp.resolve("stop").toFile().createNewFile()
        assertEquals(0, run.result().code)

        assertEquals(7, dawr("note", lease, "too late").code)
        assertEquals(8, dawr("note", lease.dropLast(8) + "wrong234", "not mine").code)
        listOf(arrayOf(lease), arrayOf(lease, " "), arrayOf(lease, "x".repeat(501))).forEach { assertEquals(64, dawr("note", *it).code) }
        assertEquals("$claimed", used)
    }

    @Test
    fun `a person who takes over stops the command and gets the device`() {
        val run = inBackground(*sh("echo \$\$ > pid; sleep 50"))
        waitForFile("pid")
        val ledger = Ledger.open(DawrHome.resolve(mapOf("DAWR_HOME" to "$home")))

        ledger.use { it.takeOver(1, "Sam", "a demo", setOf("android:avd:Pixel_7"), now) }

        val back = "dawr: ask for it back: dawr claim --device android:avd:Pixel_7 --wait --ask \"REASON\" --back $lease"
        assertEquals(Run(6, "", "dawr: stopped the command, because lease 1 was lost: taken_over, a demo\n$back\n"), run.result())
        val busy = dawr("claim", "--device", "Pixel")
        assertEquals(3, busy.code)
        assertContains(busy.err, "android:avd:Pixel_7  held by Sam (person) for 0s, until released\n")
        assertContains(dawr("status").out, Regex("Sam \\(person\\) +- +0s +until released\n"))
        assertContains(dawr("list").out, Regex(" Sam \\(person\\) +-\n"))
    }

    @Test
    fun `release lets the command finish and holds the device until then`() {
        val run = inBackground(*sh("echo \$\$ > pid; while [ ! -e stop ]; do sleep 0.05; done; exit 4"))
        waitForFile("pid")

        assertEquals("Released lease 1. android:avd:Pixel_7 is free when the running command has finished.\n", dawr("release", lease).out)

        assertEquals("ending", leaseState())
        assertContains(dawr("list").out, Regex("Pixel_7 .* tests \\(ending\\) +-\n"))
        val busy = dawr("claim", "--device", "Pixel")
        assertEquals(3, busy.code)
        assertContains(busy.err, "ending, and free when the running command of tests has finished\n")
        assertEquals(7, exec(*sh("touch ran")).code)
        Files.createFile(temp.resolve("stop"))
        assertEquals(Run(4, "", ""), run.result())
        assertEquals(0, dawr("claim", "--device", "Pixel").code)
        assertFalse(temp.resolve("ran").exists())
    }

    @Test
    fun `a device that moved is found again`() {
        found = listOf(pixel.copy(nativeId = "emulator-5556"), pixel.copy(id = "android:avd:Other", name = "Other"))

        val run = exec("--", "sh", "-c", "echo \"\$1 \$ANDROID_SERIAL\" > '$temp/out'", "sh", "{device}")

        assertEquals(Run(0, "", ""), run)
        assertEquals("emulator-5556 emulator-5556", waitForFile("out"))
        assertEquals(1, looks)
    }

    @Test
    fun `a device that is not online gets no command`() {
        found = listOf(phone)

        assertEquals(Run(4, "", "android:avd:Pixel_7 is offline, so the command did not run.\n"), exec(*sh("touch ran")))
        assertFalse(temp.resolve("ran").exists())
    }

    @Test
    fun `a device that is shut down has to boot first`() {
        found = listOf(pixel.copy(nativeId = "Pixel_7", state = DeviceState.SHUTDOWN))

        val run = exec(*sh("touch ran"))

        assertEquals(Run(4, "", "android:avd:Pixel_7 is shutdown, so the command did not run. Start it with `dawr boot LEASE`.\n"), run)
    }

    @Test
    fun `a simulator that was shut down after the claim gets no command`() {
        found = listOf(iPhone)
        lease = dawr("claim", "--platform", "ios").out.lines().first().removePrefix("lease: ")
        found = listOf(iPhone.copy(state = DeviceState.SHUTDOWN))

        assertEquals(Run(4, "", "${iPhone.id} is shutdown, so the command did not run. Start it with `dawr boot LEASE`.\n"), exec(*sh("touch ran")))
        assertFalse(temp.resolve("ran").exists())
    }

    @Test
    fun `a device that does not answer gets no command`() {
        found = emptyList()
        problems = listOf("cannot read the AVD name of emulator-5554")
        unanswered = setOf("emulator-5554")

        val message = "dawr: adb: cannot read the AVD name of emulator-5554\nandroid:avd:Pixel_7 does not answer, so the command did not run.\n"
        assertEquals(Run(4, "", message), exec(*sh("touch ran")))
        assertFalse(temp.resolve("ran").exists())
    }

    @Test
    fun `a command that does not stop keeps its device`() {
        val processes = processControl()
        val left = processes.start(listOf("sleep", "50"), System.getenv())
        val stuck = object : ProcessControl by processes {
            override fun stop(process: ProcessRef, grace: Duration) = left
        }
        val err = StringBuffer()
        try {
            val code = Ledger.open(DawrHome.resolve(mapOf("DAWR_HOME" to "$home"))).use {
                CommandWatcher(clock, { err.append(it) }, Duration.ofMillis(20), stuck).run(it, HolderKey.parse(lease)!!, listOf("sh", "-c", "exit 3"), System.getenv(), null)
            }

            assertEquals(3 to "dawr: a part of the command does not stop. Its device stays held until it does.", code to err.toString())
            dawr("release", lease)
            assertEquals("ending", leaseState())
        } finally {
            processes.stop(left, Duration.ofSeconds(2))
        }
    }

    @Test
    fun `what a command leaves behind is stopped`() {
        val run = exec(*sh("sleep 50 & echo \$! > pid; exit 5"))

        assertEquals(5, run.code)
        assertFalse(runs(waitForFile("pid")))
    }

    @Test
    fun `what a command leaves behind may finish first`() {
        assertEquals(0, exec(*sh("(sleep 0.7; echo done > late) &")).code)

        assertEquals("done", temp.resolve("late").readText().trim())
    }

    @Test
    fun `a command goes on when the ledger cannot be read for a while`() {
        val run = inBackground(*sh("echo \$\$ > pid; while [ ! -e stop ]; do sleep 0.05; done"))
        waitForFile("pid")

        DriverManager.getConnection("jdbc:sqlite:${home.resolve("ledger.db")}").use { db ->
            db.createStatement().use { it.execute("ALTER TABLE leases RENAME TO hidden") }
            Thread.sleep(300)
            assertFalse(run.isDone)
            db.createStatement().use { it.execute("ALTER TABLE hidden RENAME TO leases") }
        }
        Files.createFile(temp.resolve("stop"))

        val (code, _, err) = run.result()
        assertEquals(0, code)
        assertEquals(1, err.trim().lines().size, err)
        assertContains(err, "The command goes on.")
        assertTrue(dawr("status").out.contains("exec_ended"))
    }
}
