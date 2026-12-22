package dawr.core

import kotlin.test.Test
import kotlin.test.assertEquals

class MigrationsTest {
    @Test
    fun `comments after a semicolon do not hide the next statement`() {
        val script = """
            CREATE TABLE a (
              x TEXT, -- one; two
              y TEXT
            );  -- the first table
            CREATE TABLE b (z TEXT);
            -- the end
        """.trimIndent()

        val statements = Migrations.split(script)

        assertEquals(listOf("CREATE TABLE a", "CREATE TABLE b"), statements.map { it.substringBefore(" (") })
    }
}
