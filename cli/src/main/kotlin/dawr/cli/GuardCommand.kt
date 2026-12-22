package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import dawr.core.ExitCode
import dawr.core.denial
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.putJsonObject
import java.io.InputStream
import java.nio.file.Files
import kotlin.io.path.Path

/** Checks the command in the JSON of a Claude Code hook. Returns 0 to let it run and 2 to block it. */
internal fun guard(input: InputStream, err: (String) -> Unit): Int {
    val command = try {
        Json.parseToJsonElement(input.readAllBytes().decodeToString()).jsonObject.getValue("tool_input").jsonObject["command"]
    } catch (_: IllegalArgumentException) {
        return unreadable(err)
    } catch (_: NoSuchElementException) {
        return unreadable(err)
    }
    val reason = (command as? JsonPrimitive)?.takeIf { it.isString }?.let { denial(it.content) } ?: return ExitCode.SUCCESS.code
    err(reason)
    return ExitCode.GUARD_BLOCKED.code
}

/** Claude Code treats this exit code as a failed hook, and `onFailure` says what happens then. */
private fun unreadable(err: (String) -> Unit): Int {
    err("dawr guard: cannot read the hook input")
    return 1
}

/**
 * The settings that run `dawr guard` before every shell command. Without a shell the path needs no quotes. A guard that
 * cannot run blocks the command, because nobody would notice that it is gone.
 */
internal fun hookConfig(launcher: String): String {
    val settings = buildJsonObject {
        putJsonObject("hooks") {
            putJsonArray("PreToolUse") {
                addJsonObject {
                    put("matcher", "Bash|Monitor")
                    putJsonArray("hooks") {
                        addJsonObject {
                            put("type", "command")
                            put("command", launcher)
                            putJsonArray("args") { add("guard") }
                            put("timeout", HOOK_TIMEOUT_SECS)
                            put("onFailure", "block")
                        }
                    }
                }
            }
        }
    }
    return pretty.encodeToString(settings)
}

private const val HOOK_TIMEOUT_SECS = 10

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
private val pretty = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

/** The start script sits next to the folder of the jars. */
private fun launcher(): String {
    val jar = System.getProperty("java.class.path").split(java.io.File.pathSeparator).first()
    val script = Path(jar).toAbsolutePath().parent?.parent?.resolve("bin")?.resolve("dawr")
    return if (script != null && Files.isExecutable(script)) "$script" else "dawr"
}

internal class GuardCommand(private val err: (String) -> Unit) : CliktCommand(name = "guard") {
    override fun help(context: Context) = "Checks a command for a Claude Code hook. It reads the hook's JSON from stdin."

    override fun run() {
        val code = guard(System.`in`, err)
        if (code != ExitCode.SUCCESS.code) throw ProgramResult(code)
    }
}

internal class HookConfigCommand(private val out: (String) -> Unit) : CliktCommand(name = "hook-config") {
    override fun help(context: Context) = "Prints the Claude Code settings that install the guard."

    override fun run() = out(hookConfig(launcher()))
}
