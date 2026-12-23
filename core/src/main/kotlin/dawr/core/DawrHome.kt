package dawr.core

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.Path

/** The folder that holds the ledger. */
data class DawrHome(val root: Path) {
    val ledgerFile: Path get() = root.resolve("ledger.db")

    /** Exists while an agent still has to hear a request, so that the guard need not open the ledger to find out. */
    internal val newsFile: Path get() = root.resolve("news")

    fun hasNews() = Files.exists(newsFile)

    fun create(): DawrHome {
        if (Files.isDirectory(root)) return this
        try {
            root.toAbsolutePath().parent?.let(Files::createDirectories)
            Files.createDirectories(root, *ownerOnly())
        } catch (failure: IOException) {
            throw IOException("Cannot create the folder $root: ${reason(failure)}", failure)
        }
        return this
    }

    private fun reason(failure: IOException) = when (failure) {
        is FileAlreadyExistsException -> "a file with that name exists"
        is AccessDeniedException -> "access denied"
        else -> failure.toString()
    }

    private fun ownerOnly() =
        if ("posix" in root.fileSystem.supportedFileAttributeViews()) {
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        } else {
            emptyArray()
        }

    companion object {
        fun resolve(
            env: Map<String, String> = System.getenv(),
            userHome: Path = Path(System.getProperty("user.home")),
        ): DawrHome {
            val override = env["DAWR_HOME"]?.takeIf { it.isNotBlank() }
            return DawrHome(override?.let(::Path) ?: userHome.resolve(".dawr"))
        }
    }
}
