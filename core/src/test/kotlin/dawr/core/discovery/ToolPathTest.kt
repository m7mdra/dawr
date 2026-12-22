package dawr.core.discovery

import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ToolPathTest {
    @TempDir
    lateinit var temp: Path

    private fun tool(path: String): Path {
        val file = temp.resolve(path)
        Files.createDirectories(file.parent)
        return Files.createFile(file).also { it.toFile().setExecutable(true) }
    }

    private fun find(name: String, vararg env: Pair<String, String>) = ToolPath(env.toMap(), temp.resolve("me")).find(name)

    @Test
    fun `the first match on PATH wins over the SDK`() {
        val first = tool("a/adb")
        tool("b/adb")
        tool("sdk/platform-tools/adb")
        val path = listOf("empty", "a", "b").joinToString(File.pathSeparator) { "${temp.resolve(it)}" }

        assertEquals(first, find("adb", "PATH" to path, "ANDROID_HOME" to "${temp.resolve("sdk")}"))
    }

    @Test
    fun `the SDK folders come from the environment`() {
        val adb = tool("sdk/platform-tools/adb")
        val emulator = tool("sdk/emulator/emulator")

        assertEquals(adb, find("adb", "ANDROID_HOME" to "${temp.resolve("sdk")}"))
        assertEquals(emulator, find("emulator", "ANDROID_SDK_ROOT" to "${temp.resolve("sdk")}"))
    }

    @Test
    fun `the default SDK folder is used last`() {
        val mac = tool("me/Library/Android/sdk/platform-tools/adb")

        assertEquals(mac, find("adb"))
    }

    @Test
    fun `Windows names and its Path variable work`() {
        val adb = tool("win/adb.exe")

        assertEquals(adb, find("adb", "Path" to "${temp.resolve("win")}"))
    }

    @Test
    fun `a missing tool, a folder and an empty PATH entry give nothing`() {
        Files.createDirectories(temp.resolve("dir/adb"))

        assertNull(find("adb", "PATH" to "${File.pathSeparator}${temp.resolve("dir")}"))
    }
}
