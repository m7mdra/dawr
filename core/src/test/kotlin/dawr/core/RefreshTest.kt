package dawr.core

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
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
import kotlin.test.assertTrue

class RefreshTest {
    @TempDir
    lateinit var temp: Path

    private val home by lazy { DawrHome(temp) }
    private val phone = FoundDevice("android:PHONE0001", DeviceKind.ANDROID_REAL, "PHONE0001", "P", "Android 14", 34, DeviceState.ONLINE)

    private fun adb(answer: () -> Discovery) = object : DeviceProvider {
        override val name = "adb"
        override val kinds = setOf(DeviceKind.ANDROID_REAL)
        override fun isAvailable() = true
        override fun discover() = answer()
    }

    private fun refresh(clock: Clock = Clock.systemUTC(), answer: () -> Discovery) =
        Ledger.open(home).use { it.refreshDevices(listOf(adb(answer)), clock) }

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
}
