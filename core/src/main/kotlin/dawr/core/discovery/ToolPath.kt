package dawr.core.discovery

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path

/** Finds command-line tools on `PATH`, then in the Android SDK. */
class ToolPath(env: Map<String, String>, userHome: Path) {
    private val folders: List<Path> = pathFolders(env) + sdkFolders(env, userHome)

    fun find(tool: String): Path? =
        folders.asSequence()
            .flatMap { folder -> suffixes.asSequence().map { folder.resolve(tool + it) } }
            .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }

    private fun pathFolders(env: Map<String, String>) =
        env.entries.firstOrNull { it.key.equals("PATH", ignoreCase = true) }?.value.orEmpty()
            .split(File.pathSeparator).filter { it.isNotBlank() }.map(::Path)

    private fun sdkFolders(env: Map<String, String>, userHome: Path): List<Path> {
        val fromEnv = listOf("ANDROID_HOME", "ANDROID_SDK_ROOT").mapNotNull { name -> env[name]?.takeIf { it.isNotBlank() }?.let(::Path) }
        val defaults = listOf("Library/Android/sdk", "Android/Sdk", "AppData/Local/Android/Sdk").map(userHome::resolve)
        return (fromEnv + defaults).flatMap { listOf(it.resolve("platform-tools"), it.resolve("emulator")) }
    }

    private companion object {
        val suffixes = listOf("", ".exe", ".bat", ".cmd")
    }
}
