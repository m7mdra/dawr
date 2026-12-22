package dawr.cli

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class GuardCommandTest {
    private fun guard(input: String): Pair<Int, String> {
        val err = StringBuilder()
        return guard(input.byteInputStream()) { err.appendLine(it) } to err.toString()
    }

    private fun hook(tool: String, command: String) =
        """{"session_id":"s","hook_event_name":"PreToolUse","tool_name":"$tool","tool_input":{"command":"$command","description":"d","run_in_background":false}}"""

    @Test
    fun `a blocked command exits 2 and says why`() {
        val (code, err) = guard(hook("Bash", "adb install app.apk"))

        assertEquals(2, code)
        assertContains(err, "dawr claim --platform android")
    }

    @Test
    fun `other commands and other tools pass in silence`() {
        assertEquals(0 to "", guard(hook("Bash", "ls")))
        assertEquals(0 to "", guard("""{"tool_name":"Read","tool_input":{"file_path":"adb"}}"""))
        assertEquals(2, guard(hook("Monitor", "adb logcat")).first)
    }

    @Test
    fun `input that is no hook JSON is a failure of the hook`() {
        listOf("", "nonsense", "[]", """{"tool_input":3}""").forEach {
            val (code, err) = guard(it)
            assertEquals(1, code, it)
            assertEquals("dawr guard: cannot read the hook input\n", err)
        }
    }

    @Test
    fun `a command that is nested too deeply is blocked`() {
        listOf("$(".repeat(100_000), "nohup ".repeat(100_000) + "adb shell").forEach { assertEquals(2, guard(hook("Bash", it)).first) }
    }

    @Test
    fun `the settings run this dawr by its full path`() {
        assertEquals(
            """
            {
              "hooks": {
                "PreToolUse": [
                  {
                    "matcher": "Bash|Monitor",
                    "hooks": [
                      {
                        "type": "command",
                        "command": "/opt/da wr/bin/dawr",
                        "args": [
                          "guard"
                        ],
                        "timeout": 10,
                        "onFailure": "block"
                      }
                    ]
                  }
                ]
              }
            }
            """.trimIndent(),
            hookConfig("/opt/da wr/bin/dawr"),
        )
    }
}
