package dawr.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import dawr.core.AgentRef
import dawr.core.DawrHome
import dawr.core.ExitCode
import dawr.core.HolderKey
import dawr.core.Ledger
import dawr.core.denial
import dawr.core.noToolLease
import dawr.core.recordBlocked
import dawr.core.status
import dawr.core.takeRequests
import dawr.core.toolDenial
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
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
import java.time.Instant
import kotlin.io.path.Path

/**
 * Checks the command, or the devices of an MCP tool, in the JSON of a Claude Code hook. Returns 0 to let it run and 2 to
 * block it. The agent reads what goes to [out] next to the result: who asks for a device that it holds.
 */
internal fun guard(input: InputStream, err: (String) -> Unit, out: (String) -> Unit, env: Map<String, String>): Int {
    val (hook, toolInput) = try {
        val hook = Json.parseToJsonElement(input.readAllBytes().decodeToString()).jsonObject
        hook to hook.getValue("tool_input").jsonObject
    } catch (_: IllegalArgumentException) {
        return unreadable(err)
    } catch (_: NoSuchElementException) {
        return unreadable(err)
    }
    val command = toolInput["command"].text()
    val tool = hook["tool_name"].text().orEmpty()
    val devices = if (tool.startsWith("mcp__") && !tool.endsWith("_remote_device")) devicesIn(toolInput).toSet() else emptySet()
    if (command == null && devices.isEmpty()) return ExitCode.SUCCESS.code
    val agent = hook["session_id"].text()?.let { AgentRef(it, hook["agent_id"].text()) }
    // The guard also works when the ledger does not.
    val denial = command?.let(::denial) ?: if (devices.isEmpty()) null else toolDenial(agent, tool.substringAfterLast("__"), devices, env)
    denial?.let { message ->
        err(message)
        runCatching { record(message, agent, hook["cwd"].text(), env) }
        return ExitCode.GUARD_BLOCKED.code
    }
    val requests = agent?.let { runCatching { requestsFor(it, command.orEmpty(), env) }.getOrNull() }
    if (requests != null) out(contextFor(requests))
    return ExitCode.SUCCESS.code
}

/** Also in the steps of a batch. */
private fun devicesIn(input: JsonElement): List<String> = when (input) {
    is JsonObject -> listOfNotNull(input["device"].text()) + input.values.flatMap(::devicesIn)
    is JsonArray -> input.flatMap(::devicesIn)
    else -> emptyList()
}

/** Only the ledger knows who holds a device, so without it the tool stays blocked. */
private fun toolDenial(agent: AgentRef?, tool: String, devices: Set<String>, env: Map<String, String>): String? = try {
    val ledger = Ledger.openExisting(DawrHome.resolve(env), LEDGER_PATIENCE_MS)
    if (ledger == null) noToolLease(tool, devices.first(), null) else ledger.use { it.toolDenial(agent, tool, devices, Instant.now().epochSecond) }
} catch (failure: Exception) {
    "Dawr cannot read its ledger, so it cannot check the lease for `$tool`. Run `dawr status` to see why."
}

/** Its first sentence names the command. The folder tells which project the agent works in. */
private fun record(message: String, agent: AgentRef?, folder: String?, env: Map<String, String>) {
    val place = folder?.let { Path(it).fileName?.toString() }?.ifEmpty { null }?.let { ", in $it" }.orEmpty()
    Ledger.openExisting(DawrHome.resolve(env), LEDGER_PATIENCE_MS)?.use { it.recordBlocked(agent, message.substringBefore(". ") + place, Instant.now().epochSecond) }
}

private fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun requestsFor(agent: AgentRef, command: String, env: Map<String, String>): String? {
    val home = DawrHome.resolve(env)
    val keys = HolderKey.findIn(command)
    if (keys.isEmpty() && !home.hasNews()) return null
    return Ledger.openExisting(home, LEDGER_PATIENCE_MS)?.use { ledger ->
        val devices = lazy { ledger.status().leases.associate { it.id to it.deviceId } }
        ledger.takeRequests(agent, keys, Instant.now().epochSecond).takeIf { it.isNotEmpty() }?.joinToString("\n\n") { request ->
            val key = keys.firstOrNull { it.id == request.leaseId }
            request.toText(devices.value[request.leaseId] ?: "the device", key?.toString() ?: "${request.leaseId}-SUFFIX")
        }
    }
}

private fun contextFor(requests: String) = buildJsonObject {
    putJsonObject("hookSpecificOutput") {
        put("hookEventName", "PreToolUse")
        put("additionalContext", requests)
    }
}.toString()

/** Claude Code treats this exit code as a failed hook, and `onFailure` says what happens then. */
private fun unreadable(err: (String) -> Unit): Int {
    err("dawr guard: cannot read the hook input")
    return 1
}

/**
 * The settings that run `dawr guard` before every shell command and every tool of mobile-mcp. Without a shell the path needs no quotes. A guard that
 * cannot run blocks the command, because nobody would notice that it is gone.
 */
internal fun hookConfig(launcher: String): String {
    val settings = buildJsonObject {
        putJsonObject("hooks") {
            putJsonArray("PreToolUse") {
                listOf("Bash|Monitor", "mcp__.*__mobile_.*").forEach { matcher ->
                    addJsonObject {
                        put("matcher", matcher)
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
    }
    return pretty.encodeToString(settings)
}

private const val HOOK_TIMEOUT_SECS = 10
private const val LEDGER_PATIENCE_MS = 500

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

internal class GuardCommand(private val env: Map<String, String>, private val out: (String) -> Unit, private val err: (String) -> Unit) : CliktCommand(name = "guard") {
    override fun help(context: Context) = "Checks a command for a Claude Code hook. It reads the hook's JSON from stdin."

    override fun run() {
        val code = guard(System.`in`, err, out, env)
        if (code != ExitCode.SUCCESS.code) throw ProgramResult(code)
    }
}

internal class HookConfigCommand(private val out: (String) -> Unit) : CliktCommand(name = "hook-config") {
    override fun help(context: Context) = "Prints the Claude Code settings that install the guard."

    override fun run() = out(hookConfig(launcher()))
}
