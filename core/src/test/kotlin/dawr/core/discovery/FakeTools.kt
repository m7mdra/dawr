package dawr.core.discovery

import java.util.Collections
import kotlin.io.path.Path
import kotlin.io.path.writeText

/** Answers by the command without its path. An unknown command fails, so no test can reach a real tool. */
internal class FakeTools(private val answers: Map<String, () -> String>) : CommandRunner {
    /** The provider asks from several threads. */
    val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())

    override fun run(command: List<String>): String {
        val call = (listOf(Path(command.first()).fileName.toString()) + command.drop(1)).joinToString(" ")
        calls += call
        answers[call]?.let { return it() }
        val (stem, file) = call.substringBeforeLast(" ") to command.last()
        val answer = answers["$stem FILE"] ?: throw ToolFailedException("unexpected command: $call")
        Path(file).writeText(answer())
        return ""
    }
}

internal fun tools(vararg answers: Pair<String, String>) = FakeTools(answers.associate { (call, text) -> call to { text } })

internal fun fixture(name: String) = checkNotNull(FakeTools::class.java.getResource("/dawr/discovery/$name")).readText()
