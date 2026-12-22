package dawr.core

import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.Path
import kotlin.io.path.isDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DawrHomeTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `defaults to a dot folder in the user home`() {
        assertEquals(Path("/users/sam/.dawr"), DawrHome.resolve(emptyMap(), Path("/users/sam")).root)
    }

    @Test
    fun `DAWR_HOME overrides the default`() {
        assertEquals(Path("/tmp/other"), DawrHome.resolve(mapOf("DAWR_HOME" to "/tmp/other"), Path("/users/sam")).root)
    }

    @Test
    fun `a blank DAWR_HOME counts as unset`() {
        assertEquals(Path("/users/sam/.dawr"), DawrHome.resolve(mapOf("DAWR_HOME" to " "), Path("/users/sam")).root)
    }

    @Test
    fun `the folder is created readable by its owner only`() {
        val home = DawrHome(temp.resolve("a/b")).create()

        assertTrue(home.root.isDirectory())
        if ("posix" in home.root.fileSystem.supportedFileAttributeViews()) {
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(home.root)))
        }
    }

    @Test
    fun `a file in the way is named with the reason`() {
        val file = Files.createFile(temp.resolve("taken"))

        val error = assertFailsWith<IOException> { DawrHome(file).create() }

        assertEquals("Cannot create the folder $file: a file with that name exists", error.message)
    }
}
