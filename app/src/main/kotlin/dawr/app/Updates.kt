package dawr.app

import androidx.compose.runtime.Composable
import dawr.core.DawrHome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.lang.module.ModuleDescriptor.Version
import java.net.HttpURLConnection
import java.net.URI
import java.time.Clock
import kotlin.io.path.createFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists

data class Release(val version: String, val page: String)

/** Asks GitHub once a day for a version after [current]. */
class Updates(private val current: String, private val home: DawrHome, private val clock: Clock = Clock.systemUTC(), private val newest: URI = NEWEST) {
    private val found = MutableStateFlow<Release?>(null)
    val release: StateFlow<Release?> = found.asStateFlow()
    @Volatile private var due = 0L

    /** Exists when the person does not want this. */
    private val off = home.root.resolve("no-updates")

    fun isEnabled() = !off.exists()

    fun setEnabled(enabled: Boolean) {
        if (enabled) off.deleteIfExists() else if (isEnabled()) home.create().also { off.createFile() }
        if (enabled) due = 0 else found.value = null
    }

    suspend fun run(): Unit = withContext(Dispatchers.IO) {
        while (true) {
            checkWhenDue()
            delay(LOOK_MS)
        }
    }

    fun checkWhenDue() {
        val now = clock.instant().epochSecond
        if (now < due || !isEnabled()) return
        due = try {
            found.value = newerRelease()
            now + DAY_SECS
        } catch (_: IOException) {
            now + HOUR_SECS
        }
        // The person can switch it off while GitHub answers.
        if (!isEnabled()) found.value = null
    }

    /** GitHub forwards to the page of the newest release, whose address ends with the tag. */
    private fun newerRelease(): Release? {
        val connection = newest.toURL().openConnection() as HttpURLConnection
        connection.requestMethod = "HEAD"
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        if (connection.responseCode != 200) throw IOException("GitHub answered ${connection.responseCode}")
        val page = connection.url.toString()
        val version = tag.find(page)?.groupValues?.get(1) ?: return null
        return Release(version, page).takeIf { Version.parse(version) > Version.parse(current) }
    }

    private companion object {
        val NEWEST: URI = URI("https://github.com/m7mdra/dawr/releases/latest")
        val tag = Regex("""/releases/tag/v?(\d+(?:\.\d+)*)$""")
        const val DAY_SECS = 86_400L
        const val HOUR_SECS = 3_600L
        const val LOOK_MS = 60_000L
        const val TIMEOUT_MS = 10_000
    }
}

/** Null when the build did not set a version, as in a test. */
fun updates(home: DawrHome): Updates? = System.getProperty("dawr.version")?.let { Updates(it, home) }

fun Release.notice() = "Dawr $version is available"

@Composable
fun UpdateButton(release: Release, open: (String) -> Unit) = SmallButton(release.notice(), colors.person) { open(release.page) }
