package dawr.app

import dawr.core.DawrHome
import dawr.core.DeviceKind
import dawr.core.DeviceProvider
import dawr.core.DeviceState
import dawr.core.Discovery
import dawr.core.FoundDevice
import dawr.desk.Action
import dawr.desk.Desk
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** `dawr` processes of agents, two open apps and a person on one ledger. */
@DisabledOnOs(OS.WINDOWS)
class DeskAndCliTest {
    @TempDir
    lateinit var temp: Path

    private val serials = listOf("ONE01", "TWO02")
    private val home get() = DawrHome(temp.resolve("home"))
    private val inUse get() = temp.resolve("use")

    private object Phones : DeviceProvider {
        override val name = "adb"
        override val kinds = setOf(DeviceKind.ANDROID_REAL)
        override fun isAvailable() = true
        override fun discover() =
            Discovery(listOf("ONE01", "TWO02").map { FoundDevice("android:$it", DeviceKind.ANDROID_REAL, it, it, "Android 14", 34, DeviceState.ONLINE) })
    }

    private fun tool(name: String, script: String) =
        temp.resolve("tools").createDirectories().resolve(name).apply { writeText("#!/bin/sh\n$script\n") }.toFile().setExecutable(true)

    // `mkdir` fails when another holder uses the device at the same moment.
    private val agent = """
        set -e
        for round in 1 2 3; do
            out=${'$'}(dawr claim --queue --owner "${'$'}1")
            case ${'$'}out in ticket:*) out=${'$'}(dawr wait --ticket "${'$'}(echo "${'$'}out" | sed -n 's/^ticket: //p')" --timeout 60s) ;; esac
            lease=${'$'}(echo "${'$'}out" | sed -n 's/^lease: //p')
            dawr exec "${'$'}lease" -- sh -c 'mkdir "${'$'}USE/${'$'}ANDROID_SERIAL" && sleep 0.05 && rmdir "${'$'}USE/${'$'}ANDROID_SERIAL" && echo "${'$'}ANDROID_SERIAL" >> "${'$'}USE.log"'
            dawr release "${'$'}lease"
        done
    """.trimIndent()

    private fun start(name: String): Process {
        val builder = ProcessBuilder("/bin/sh", "-c", agent, "agent", name).redirectErrorStream(true).redirectOutput(temp.resolve("$name.log").toFile())
        val command = Path(System.getProperty("dawr.runtime")).resolve("cli/bin")
        builder.environment().apply {
            clear()
            putAll(mapOf("DAWR_HOME" to "${home.root}", "USE" to "$inUse", "PATH" to "${temp.resolve("tools")}:$command:/usr/bin:/bin"))
        }
        return builder.start()
    }

    @Test
    fun `a device never has two holders and every ticket gets its turn`() {
        tool("adb", """case "$*" in "devices -l") printf 'List of devices attached\n${serials.joinToString("") { "$it device\\n" }}' ;; *) printf "P\n14\n34\n$2\nqcom\n\n\n" ;; esac""")
        tool("emulator", "exit 0")
        tool("xcrun", "exit 1")
        inUse.createDirectories()
        val desks = List(2) { Desk(home, listOf(Phones), Clock.systemUTC(), "Sam") }
        desks.forEach(Desk::look)
        var running = true
        val apps = desks.map { desk -> thread { while (running) { desk.look(); Thread.sleep(20) } } }

        val agents = List(6) { "agent$it" }
        val processes = agents.map(::start)
        var turns = 0
        try {
            while (processes.any { it.isAlive }) if (takeTurn(desks[0])) turns++
            assertEquals(agents.map { it to 0 }, agents.zip(processes).map { (name, process) -> name to process.waitFor() }, agents.joinToString("\n") { temp.resolve("$it.log").readText() })
        } finally {
            running = false
            apps.forEach { it.join() }
            processes.forEach { it.destroyForcibly().waitFor(5, TimeUnit.SECONDS) }
        }

        assertEquals(18, temp.resolve("use.log").readLines().size)
        assertTrue(turns > 0)
        desks[1].refresh()
        val board = assertNotNull(desks[1].state.value.board)
        assertEquals(emptyList(), board.cards.mapNotNull { it.lease })
        assertEquals(emptyList(), board.queue)
    }

    /** The person waits like everyone else, uses the phone and gives it back. */
    private fun takeTurn(desk: Desk): Boolean {
        desk.perform(Action.Queue("android:ONE01"))
        val end = System.nanoTime() + 30_000_000_000
        while (System.nanoTime() < end) {
            val lease = desk.state.value.board?.cards?.firstNotNullOfOrNull { card -> card.lease?.takeIf { it.ofPerson } }
            if (lease == null) {
                Thread.sleep(10)
                continue
            }
            Files.createDirectory(inUse.resolve("ONE01"))
            Thread.sleep(20)
            Files.delete(inUse.resolve("ONE01"))
            desk.perform(Action.Release(lease.id))
            return true
        }
        error("no turn in 30 seconds")
    }
}
