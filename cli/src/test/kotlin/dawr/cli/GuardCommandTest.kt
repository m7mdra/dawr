package dawr.cli

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class GuardCommandTest {
    @TempDir
    lateinit var home: Path

    private fun guard(input: String): Pair<Int, String> {
        val err = StringBuilder()
        return guard(input.byteInputStream(), { err.appendLine(it) }, { err.appendLine(it) }, mapOf("DAWR_HOME" to "$home")) to err.toString()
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
        listOf("$(", "(", "$((", "nohup ", "eval ", "cat <<E\n$(").forEach {
            assertEquals(2 to "This command is nested too deeply to check. Split it.\n", guard(hook("Bash", it.repeat(100_000) + "ls")), it)
        }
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
                  },
                  {
                    "matcher": "mcp__.*(__mobile_|[Xx][Cc]ode|[Mm]obile[Bb]uild|[Ii][Oo][Ss][-_][Ss]im|__ui_|[Mm]aestro|[Aa]ppium|__DeviceInteraction|__launch_app)",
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
