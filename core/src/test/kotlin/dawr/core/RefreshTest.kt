package dawr.core

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RefreshTest {
    @TempDir
    lateinit var temp: Path

    private val home by lazy { DawrHome(temp) }
    private val phone = FoundDevice("android:PHONE0001", DeviceKind.ANDROID_REAL, "PHONE0001", "P", "Android 14", 34, DeviceState.ONLINE)

    private fun adb(available: Boolean = true, answer: () -> Discovery) = object : DeviceProvider {
        override val name = "adb"
        override val kinds = setOf(DeviceKind.ANDROID_REAL)
        override fun isAvailable() = available
        override fun discover() = answer()
    }

    private fun refresh(clock: Clock = Clock.systemUTC(), answer: () -> Discovery) =
        Ledger.open(home).use { it.refreshDevices(listOf(adb(answer = answer)), clock) }

    private fun at(second: Long) = Clock.fixed(Instant.ofEpochSecond(second), ZoneOffset.UTC)

    @Test
    fun `an older answer never replaces a newer one`() {
        val slowStarted = CountDownLatch(1)
        val answerSlow = CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { pool ->
            val slow = pool.submit(Callable { refresh { slowStarted.countDown(); answerSlow.await(5, TimeUnit.SECONDS); Discovery(listOf(phone)) } })
            slowStarted.await(5, TimeUnit.SECONDS)
            val fast = pool.submit(Callable { refresh { Discovery(emptyList()) } })
            Thread.sleep(300)
            answerSlow.countDown()
            slow.get()
            fast.get()
        }

        assertEquals(listOf(DeviceState.OFFLINE), Ledger.open(home).use { ledger -> ledger.listDevices().map { it.device.state } })
    }

    @Test
    fun `callers that waited share one look that started after they asked`() {
        val looks = AtomicInteger()
        val barrier = CyclicBarrier(10)
        val results = Executors.newFixedThreadPool(10).use { pool ->
            List(10) {
                pool.submit(Callable {
                    barrier.await()
                    val asked = Instant.now()
                    asked to refresh { looks.incrementAndGet(); Thread.sleep(150); Discovery(listOf(phone), listOf("cannot list AVDs")) }
                })
            }.map { it.get() }
        }

        assertTrue(looks.get() <= 3, "${looks.get()} looks")
        assertTrue(results.all { (asked, refresh) -> refresh.startedAt >= asked.minusMillis(1) })
        assertEquals(setOf(setOf(phone.id) to listOf("adb: cannot list AVDs")), results.map { it.second.answered to it.second.warnings }.toSet())
    }

    @Test
    fun `every later call looks again`() {
        val looks = AtomicInteger()
        val count = { looks.incrementAndGet(); Discovery(emptyList()) }

        refresh(at(100), count)
        refresh(at(100), count)
        refresh(at(200), count)

        assertEquals(3, looks.get())
    }

    @Test
    fun `a stamp from the future or an unreadable one is not trusted`() {
        val looks = AtomicInteger()
        val count = { looks.incrementAndGet(); Discovery(emptyList()) }

        refresh(at(5_000), count)
        refresh(at(100), count)
        listOf("", "garbage", "123", "{\"startedAtMs\":1", "{\"startedAtMs\":300000}").forEach {
            temp.resolve("refresh.lock").writeText(it)
            refresh(at(200), count)
        }

        assertEquals(7, looks.get())
    }

    @Test
    fun `only devices that answered in this look are named, by the id of their row`() {
        val locked = FoundDevice("android:CABLE1", DeviceKind.ANDROID_REAL, "CABLE1", null, null, null, DeviceState.UNAUTHORIZED)
        fun answered(answer: () -> Discovery) = refresh(at(100), answer).answered

        assertEquals(setOf(phone.id), answered { Discovery(listOf(phone.copy(nativeId = "CABLE1"))) })
        assertEquals(setOf(phone.id), answered { Discovery(listOf(locked)) })
        assertEquals(emptySet(), answered { Discovery(emptyList(), listOf("cannot identify"), setOf("CABLE1")) })
        assertEquals(emptySet(), answered { error("cannot connect") })
    }

    @Test
    fun `a caller learns that it looks itself, but not when it takes the result of another`() {
        val own = AtomicInteger()
        val inLook = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        fun look(answer: () -> Discovery) =
            Ledger.open(home).use { it.refreshDevices(listOf(adb(answer = answer)), Clock.systemUTC()) { own.incrementAndGet() } }

        Executors.newFixedThreadPool(3).use { pool ->
            val first = pool.submit(Callable { look { inLook.countDown(); goOn.await(5, TimeUnit.SECONDS); Discovery(listOf(phone)) } })
            inLook.await(5, TimeUnit.SECONDS)
            assertEquals(1, own.get())
            val others = List(2) { pool.submit(Callable { look { Discovery(listOf(phone)) } }) }
            Thread.sleep(300)
            assertEquals(1, own.get())
            goOn.countDown()
            (others + first).forEach { it.get() }
        }

        assertEquals(2, own.get())
    }

    @Test
    fun `a look without a tool that this command has is not shared`() {
        val looks = AtomicInteger()
        fun looksAfter(missing: String, available: Boolean): Int {
            Ledger.open(home).use { ledger ->
                temp.resolve("refresh.lock").writeText("""{"startedAtMs":150000,"answered":[],"warnings":[],"missing":[$missing]}""")
                val times = ArrayDeque(listOf(100L, 200L, 200L))
                val clock = object : Clock() {
                    override fun getZone() = ZoneOffset.UTC
                    override fun withZone(zone: ZoneId) = this
                    override fun instant() = Instant.ofEpochSecond(times.removeFirstOrNull() ?: 200)
                }
                looks.set(0)
                ledger.refreshDevices(listOf(adb(available) { looks.incrementAndGet(); Discovery(emptyList()) }), clock)
            }
            return looks.get()
        }

        assertEquals(0, looksAfter(missing = "", available = true))
        assertEquals(1, looksAfter(missing = "\"adb\"", available = true))
        assertEquals(0, looksAfter(missing = "\"adb\"", available = false))
        assertEquals(0, looksAfter(missing = "\"simctl\"", available = true))
    }

    @Test
    fun `a look names the tools that it lacked`() {
        val missing = Ledger.open(home).use { it.refreshDevices(listOf(adb(available = false) { error("asked") }), at(100)).missing }

        assertEquals(setOf("adb"), missing)
        assertEquals(emptySet(), refresh(at(200)) { error("cannot connect") }.missing)
    }

    @Test
    fun `waiting for another thread that looks has a limit`() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        Executors.newSingleThreadExecutor().use { pool ->
            pool.submit(Callable { refresh { started.countDown(); finish.await(5, TimeUnit.SECONDS); Discovery(emptyList()) } })
            started.await(5, TimeUnit.SECONDS)
            Ledger.open(home).use { ledger ->
                assertFailsWith<LookBlockedException> { ledger.refreshDevices(emptyList(), Clock.systemUTC(), Duration.ofMillis(100)) }
            }
            finish.countDown()
        }
    }

    @Test
    fun `waiting for another process that looks has a limit`() {
        Ledger.open(home).use { ledger ->
            val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
            val holder = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), "dawr.core.HoldLockKt", temp.resolve("refresh.lock").toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            try {
                assertEquals("locked", holder.inputReader().readLine())
                val start = System.nanoTime()
                val blocked = assertFailsWith<LookBlockedException> { ledger.refreshDevices(emptyList(), Clock.systemUTC(), Duration.ofSeconds(1)) }
                assertTrue(System.nanoTime() - start < 10_000_000_000, "the limit came too late")
                assertEquals("Another dawr process has been looking for devices for over 1s. If it hangs, stop it and try again.", blocked.message)
            } finally {
                holder.destroyForcibly().waitFor()
            }
            ledger.refreshDevices(emptyList(), Clock.systemUTC(), Duration.ofSeconds(1))
        }
    }
}
