package dawr.desk

import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.isWritable

/** Links the `dawr` [command] of the app into the first of the [folders] that takes it. */
class CommandLink(private val command: Path, private val folders: List<Path>) {
    sealed interface Result {
        data class Installed(val link: Path) : Result

        /** [link] is a file, not a link, so it is not from Dawr. */
        data class InTheWay(val link: Path) : Result

        /** The person has to run [command] in a terminal. */
        data class NeedsAdmin(val command: String) : Result
    }

    private val links = folders.map { it.resolve("dawr") }

    fun install(): Result {
        // An old link comes first on PATH or hides the new one, so it is replaced where it is.
        val link = links.firstOrNull { it.exists(NOFOLLOW_LINKS) }
            ?: links.firstOrNull { it.parent.isDirectory() && it.parent.isWritable() }
        return when {
            link == null -> needsAdmin(links.first())
            !link.isSymbolicLink() && link.exists(NOFOLLOW_LINKS) -> Result.InTheWay(link)
            !link.parent.isWritable() -> needsAdmin(link)
            else -> {
                if (link.isSymbolicLink()) link.deleteExisting()
                Result.Installed(link.createSymbolicLinkPointingTo(command))
            }
        }
    }

    private fun needsAdmin(link: Path) = Result.NeedsAdmin("sudo mkdir -p ${quoted(link.parent)} && sudo ln -sfn ${quoted(command)} ${quoted(link)}")

    private fun quoted(path: Path) = "'${"$path".replace("'", "'\\''")}'"
}

/** Null when this process is not an installed app with a command in its [runtime]. */
fun commandLink(
    runtime: Path = Path(System.getProperty("java.home")),
    system: String = System.getProperty("os.name"),
    userHome: Path = Path(System.getProperty("user.home")),
): CommandLink? {
    val command = runtime.resolve("cli/bin/dawr")
    val second = when {
        system.startsWith("Windows") || goesAway("$command") || !command.isRegularFile() -> return null
        system.startsWith("Mac") -> Path("/opt/homebrew/bin")
        else -> userHome.resolve(".local/bin")
    }
    return CommandLink(command, listOf(Path("/usr/local/bin"), second))
}

/** macOS runs an app from a disk image, or a fresh download from a copy that it deletes later. */
internal fun goesAway(path: String) = path.startsWith("/Volumes/") || "/AppTranslocation/" in path
