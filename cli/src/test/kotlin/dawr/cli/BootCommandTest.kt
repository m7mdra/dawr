package dawr.cli

import dawr.core.DawrHome
import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import dawr.core.Ledger
import dawr.core.discovery.ToolFailedException
import dawr.core.revoke
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class BootCommandTest {
    @TempDir
    lateinit var home: Path

    private data class Run(val code: Int, val out: String, val err: String)

    private val stopped = FoundDevice("android:avd:Pixel_7", DeviceKind.ANDROID_EMU, "Pixel_7", "Pixel_7", "Android 14", 34, DeviceState.SHUTDOWN)
    private val running = stopped.copy(nativeId = "emulator-5554", state = DeviceState.ONLINE)

    @Volatile private var now = 10_000L
    @Volatile private var found = stopped
    @Volatile private var ready = false
    @Volatile private var onBoot: (Path) -> Long? = { found = running; null }
    @Volatile private var boots = 0

    private val adb = object : DeviceProvider {
        override val name = "adb"
        override val kinds = setOf(DeviceKind.ANDROID_EMU, DeviceKind.ANDROID_REAL)
        override fun isAvailable() = true
        override fun discover() = Discovery(listOf(found))
        override fun boot(device: Device, log: Path) = onBoot(log).also { boots++ }
        override fun isReady(device: Device) = ready
    }

    private val clock = object : Clock() {
        override fun instant(): Instant = Instant.ofEpochSecond(now)
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId) = this
    }

    private fun dawr(vararg args: String): Run {
        val out = StringBuffer()
        val err = StringBuffer()
        val env = mapOf("DAWR_HOME" to "$home", "DAWR_OWNER" to "tests")
        val code = Cli(env, clock, { out.append(it + "\n") }, { err.append(it + "\n") }, listOf(adb), Timing(pause = Duration.ofMillis(20))).run(args.toList())
        return Run(code, out.toString(), err.toString())
    }

    private fun claim() = dawr("claim").out.lines().first().removePrefix("lease: ")

    private fun inBackground(vararg args: String): CompletableFuture<Run> = CompletableFuture.supplyAsync { dawr(*args) }

    private fun waitForBoot() {
        repeat(500) { if (boots > 0) return else Thread.sleep(10) }
        error("no boot")
    }

    @Test
    fun `claim says how to start a device that is shut down`() {
        val run = dawr("claim")
        val lease = run.out.lines().first().removePrefix("lease: ")

        assertEquals(
            """
            lease: $lease
            device: android:avd:Pixel_7 (Pixel_7, Android 14, shutdown)
            idle timeout: 30m
            boot: dawr boot $lease
            use: dawr exec $lease -- <command>
            requests: dawr requests $lease --wait    (as a background command, to hear when somebody else needs the device)
            release: dawr release $lease

            """.trimIndent(),
            run.out,
        )
    }

    @Test
    fun `boot starts the device, waits until it is ready and keeps the lease`() {
        val lease = claim()
        val run = inBackground("boot", lease)
        waitForBoot()

        now += 1_000_000
        assertContains(dawr("status").out, " running\n")
        Thread.sleep(100)
        assertFalse(run.isDone)
        ready = true

        val use = "use: dawr exec LEASE -- <command>    (\"{device}\" expands to emulator-5554)"
        assertEquals(Run(0, "ready: android:avd:Pixel_7 (emulator-5554, Android 14)\n$use\n", "dawr: starting android:avd:Pixel_7\n"), run.get(20, TimeUnit.SECONDS))
        assertEquals(1, boots)
        assertContains(dawr("status").out, Regex("exec_ended .* ready \\(277h 46m\\) dawr boot\n"))
        assertContains(dawr("status").out, "0s of 30m")
    }

    @Test
    fun `a device that runs is not started again`() {
        found = running
        ready = true

        assertEquals(0, dawr("boot", claim()).code)
        assertEquals(0, boots)
    }

    @Test
    fun `a device that is not ready in time gives 5 and keeps the lease`() {
        val run = dawr("boot", claim(), "--timeout", "1s")

        assertEquals(5, run.code)
        assertContains(run.err, "android:avd:Pixel_7 was not ready after 1s. It may still be starting.\n")
        assertContains(dawr("status").out, "0s of 30m")
    }

    @Test
    fun `an emulator that stops while it starts shows its reason at once`() {
        val gone = ProcessBuilder(ProcessHandle.current().info().command().get(), "-version").start().also { it.waitFor() }.pid()
        onBoot = { log -> log.writeText("INFO | starting\nERROR | Not enough space\nINFO | bye\n"); gone }

        val run = dawr("boot", claim())

        assertEquals(1, run.code)
        assertContains(run.err, "android:avd:Pixel_7 stopped while it was starting: ERROR | Not enough space. See ${home.resolve("boot-Pixel_7.log")}\n")
    }

    @Test
    fun `a tool that cannot start the device gives one line`() {
        onBoot = { throw ToolFailedException("the `emulator` tool is missing") }

        val run = dawr("boot", claim())

        assertEquals(1, run.code)
        assertEquals("dawr: starting android:avd:Pixel_7\ncannot start android:avd:Pixel_7: the `emulator` tool is missing\n", run.err)
    }

    @Test
    fun `only the holder starts a device, and only one that can start`() {
        val lease = claim()

        assertEquals(8, dawr("boot", "1").code)
        assertEquals(7, dawr("boot", "9-wrong234").code)
        dawr("release", lease)
        assertEquals(7, dawr("boot", lease).code)
        found = FoundDevice("android:PHONE", DeviceKind.ANDROID_REAL, "PHONE", "Phone", null, null, DeviceState.ONLINE)
        assertEquals(64, dawr("boot", claim()).code)
        assertEquals(0, boots)
    }

    @Test
    fun `a revoked lease ends the wait`() {
        val run = inBackground("boot", claim())
        waitForBoot()

        Ledger.open(DawrHome(home)).use { it.revoke(1, "I need it", now) }

        val result = run.get(20, TimeUnit.SECONDS)
        assertEquals(6, result.code)
        assertContains(result.err, "lease 1 was lost: revoked, I need it\n")
    }

    @Test
    fun `a lease can be bound to a process`() {
        val java = ProcessHandle.current().info().command().get()
        val gone = ProcessBuilder(java, "-version").start().also { it.waitFor() }.pid()
        val owner = ProcessBuilder("sleep", "50").start()
        val nextOwner = ProcessBuilder("sleep", "50").start()
        try {
            assertEquals(64, dawr("claim", "--bind-pid", "$gone").code)
            assertEquals(64, dawr("claim", "--bind-pid", "x").code)
            assertContains(dawr("claim", "--queue", "--bind-pid", "${owner.pid()}").err, "Give --bind-pid to `dawr wait`.")
            assertEquals(0, dawr("claim", "--bind-pid", "${owner.pid()}").code)
            val ticket = dawr("claim", "--queue").out.lines().first().removePrefix("ticket: ")
            val wait = inBackground("wait", "--ticket", ticket, "--bind-pid", "${nextOwner.pid()}")
            owner.destroy()
            owner.waitFor()

            assertEquals(0, wait.get(20, TimeUnit.SECONDS).code)
            assertContains(dawr("status").out, Regex("Leases\n.*\n {2}2 "))
            nextOwner.destroy()
            nextOwner.waitFor()
            assertContains(dawr("status").out, Regex("Leases\n {2}none"))
        } finally {
            owner.destroy()
            nextOwner.destroy()
        }
    }
}
