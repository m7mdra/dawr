package dawr.core

/** One command of a shell line, without quotes and redirections. [input] is its here-document. */
internal class ShellCommand(val words: List<String>) {
    var input: String? = null
}

/** Every command that a shell would run for [text], also the ones inside `$(...)`, backquotes and brackets. */
internal fun shellCommands(text: String): List<ShellCommand> = ShellReader(text).read()

private class ShellReader(private val text: String) {
    private class HereDocument(val end: String, val stripTabs: Boolean, val part: Part)

    /** The command that is being read. */
    private class Part {
        val words = mutableListOf<String>()
        var word: StringBuilder? = null
        var next = Next.WORD
        var command: ShellCommand? = null

        fun add(char: Char) {
            (word ?: StringBuilder().also { word = it }).append(char)
        }
    }

    private enum class Next { WORD, FILE, DOCUMENT, INDENTED_DOCUMENT }

    private val commands = mutableListOf<ShellCommand>()
    private val documents = mutableListOf<HereDocument>()
    private var position = 0

    fun read(): List<ShellCommand> {
        readUntil(null)
        return commands
    }

    private fun startsWith(prefix: String) = text.startsWith(prefix, position)

    /** Reads commands up to [end], which is a closing bracket, or to the end of the text. */
    private fun readUntil(end: Char?) {
        var part = Part()
        fun finish(keep: Boolean = true) {
            endWord(part)
            if (keep && part.words.isNotEmpty()) commands += ShellCommand(part.words).also { part.command = it }
            part = Part()
        }
        while (position < text.length) {
            val char = text[position]
            when {
                char == end -> {
                    position++
                    return finish()
                }
                char == '\n' -> {
                    position++
                    finish()
                    readDocuments()
                }
                char.isWhitespace() -> {
                    position++
                    endWord(part)
                }
                char == '#' && part.word == null -> position = text.indexOf('\n', position).takeIf { it >= 0 } ?: text.length
                char == ';' || char == '|' -> {
                    position++
                    finish()
                }
                startsWith("&>") -> redirect(part)
                char == '&' -> {
                    position++
                    finish()
                }
                startsWith("<(") || startsWith(">(") -> {
                    position += 2
                    part.add('-')
                    readUntil(')')
                }
                char == '<' || char == '>' -> redirect(part)
                char == '(' -> {
                    position++
                    finish()
                    readUntil(')')
                }
                // The pattern of a `case`.
                char == ')' -> {
                    position++
                    finish(keep = false)
                }
                else -> readPart(part)
            }
        }
        finish()
    }

    private fun endWord(part: Part) {
        val word = part.word?.toString() ?: return
        part.word = null
        when (part.next) {
            Next.WORD -> part.words += word
            Next.FILE -> Unit
            Next.DOCUMENT -> documents += HereDocument(word, stripTabs = false, part)
            Next.INDENTED_DOCUMENT -> documents += HereDocument(word, stripTabs = true, part)
        }
        part.next = Next.WORD
    }

    private fun redirect(part: Part) {
        // A number in front belongs to the redirection, as in 2>&1.
        if (part.word?.all { it.isDigit() } == true) part.word = null
        endWord(part)
        part.next = when {
            startsWith("<<<") -> Next.FILE
            startsWith("<<-") -> Next.INDENTED_DOCUMENT
            startsWith("<<") -> Next.DOCUMENT
            else -> Next.FILE
        }
        if (part.next == Next.INDENTED_DOCUMENT) position += 3 else while (position < text.length && text[position] in "<>&|") position++
    }

    private fun readDocuments() {
        documents.forEach { document ->
            val body = StringBuilder()
            while (position < text.length) {
                val lineEnd = text.indexOf('\n', position).takeIf { it >= 0 } ?: text.length
                val line = text.substring(position, lineEnd).let { if (document.stripTabs) it.trimStart('\t') else it }
                position = minOf(lineEnd + 1, text.length)
                if (line == document.end) break
                body.append(line).append('\n')
            }
            document.part.command?.input = body.toString()
        }
        documents.clear()
    }

    /** Reads one character, one quoted text or one `$(...)` of a word. */
    private fun readPart(part: Part) {
        val char = text[position]
        when {
            char == '\\' -> {
                val escaped = text.getOrNull(position + 1)
                position += 2
                if (escaped != null && escaped != '\n') part.add(escaped)
            }
            char == '\'' -> {
                val end = text.indexOf('\'', position + 1).takeIf { it >= 0 } ?: text.length
                part.word = (part.word ?: StringBuilder()).append(text, position + 1, end)
                position = end + 1
            }
            char == '"' -> {
                position++
                part.word = part.word ?: StringBuilder()
                while (position < text.length && text[position] != '"') if (!readSubstitution(part)) readQuoted(part)
                position++
            }
            !readSubstitution(part) -> {
                part.add(char)
                position++
            }
        }
    }

    private fun readQuoted(part: Part) {
        if (text[position] == '\\' && text.getOrNull(position + 1) in setOf('"', '\\', '$', '`', '\n')) position++
        if (text.getOrNull(position)?.takeIf { it != '\n' || text[position - 1] != '\\' } != null) part.add(text[position])
        position++
    }

    /** Reads the commands of a `$(...)` or of backquotes. False when there is none here. */
    private fun readSubstitution(part: Part): Boolean {
        when {
            startsWith("$((") -> {
                part.add('0')
                position = text.indexOf("))", position).takeIf { it >= 0 }?.plus(2) ?: text.length
            }
            startsWith("$(") -> {
                part.add('$')
                position += 2
                readUntil(')')
            }
            startsWith("`") -> {
                part.add('$')
                val end = text.indexOf('`', position + 1).takeIf { it >= 0 } ?: text.length
                commands += shellCommands(text.substring(position + 1, end))
                position = end + 1
            }
            else -> return false
        }
        return true
    }
}
