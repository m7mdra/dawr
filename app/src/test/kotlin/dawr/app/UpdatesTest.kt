@file:OptIn(ExperimentalTestApi::class)

package dawr.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import com.sun.net.httpserver.HttpServer
import dawr.core.DawrHome
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdatesTest {
    @TempDir
    lateinit var temp: Path

    /** Forwards like GitHub: to the newest release, or to the empty list when there is none. */
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { exchange ->
            if (exchange.requestURI.path == "/releases/latest") {
                asked.incrementAndGet()
                exchange.responseHeaders.add("Location", newest)
                exchange.sendResponseHeaders(302, -1)
            } else {
                exchange.sendResponseHeaders(200, -1)
            }
            exchange.close()
        }
        start()
    }
    private val asked = AtomicInteger()
    private var newest = "/releases"
    private val address = "http://${server.address.hostString}:${server.address.port}"

    private var time = Instant.parse("2026-01-01T08:00:00Z")
    private val clock = object : Clock() {
        override fun instant() = time
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId) = this
    }

    private fun updates(current: String = "0.9.1") = Updates(current, DawrHome(temp.resolve("home")), clock, URI("$address/releases/latest"))

    @AfterEach
    fun stop() = server.stop(0)

    @Test
    fun `a newer release is found with its page`() {
        newest = "/releases/tag/v0.10.0"

        val updates = updates().apply { checkWhenDue() }

        assertEquals(Release("0.10.0", "$address/releases/tag/v0.10.0"), updates.release.value)
    }

    @Test
    fun `nothing is shown for the same version, an older one, an odd one or none`() {
        listOf("/releases/tag/v0.9.1", "/releases/tag/v0.9", "/releases/tag/0.8.12", "/releases/tag/v1.0.0-beta", "/releases/tag/nightly", "/releases").forEach {
            newest = it
            assertNull(updates().apply { checkWhenDue() }.release.value, it)
        }
        assertEquals(6, asked.get())
    }

    @Test
    fun `GitHub is asked once a day, and an hour after a failure`() {
        val updates = updates()
        fun after(wait: Duration): Int {
            time += wait
            updates.checkWhenDue()
            return asked.get()
        }
        assertEquals(1, after(Duration.ZERO))
        assertEquals(1, after(Duration.ofHours(23)))
        assertEquals(2, after(Duration.ofHours(1)))

        newest = "http://${server.address.hostString}:1/"
        assertEquals(3, after(Duration.ofDays(1)))
        assertEquals(3, after(Duration.ofMinutes(59)))
        newest = "/releases/tag/v1.0"
        assertEquals(4, after(Duration.ofMinutes(1)))
        assertEquals("1.0", updates.release.value?.version)
    }

    @Test
    fun `a failure keeps what was found before`() {
        newest = "/releases/tag/v1.0"
        val updates = updates().apply { checkWhenDue() }
        server.stop(0)
        time += Duration.ofDays(1)

        updates.checkWhenDue()

        assertEquals("1.0", updates.release.value?.version)
    }

    @Test
    fun `switching it off hides the notice, asks nobody and is remembered`() {
        newest = "/releases/tag/v1.0"
        val updates = updates().apply { checkWhenDue() }
        assertTrue(updates.isEnabled())

        updates.setEnabled(false)
        time += Duration.ofDays(2)
        updates.checkWhenDue()
        val afterRestart = updates().apply { checkWhenDue() }

        assertNull(updates.release.value)
        assertNull(afterRestart.release.value)
        assertFalse(afterRestart.isEnabled())
        assertEquals(1, asked.get())

        updates.setEnabled(true)
        updates.checkWhenDue()
        assertEquals("1.0", updates.release.value?.version)
        assertTrue(updates().isEnabled())
    }

    @Test
    fun `the button names the version and opens its page`() = runComposeUiTest {
        val opened = mutableListOf<String>()
        setContent { DeskTheme { UpdateButton(Release("0.10.0", "https://example.org/v0.10.0"), opened::add) } }

        onNodeWithText("Dawr 0.10.0 is available").performClick()

        assertEquals(listOf("https://example.org/v0.10.0"), opened)
    }
}
