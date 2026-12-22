package dawr.core

/** One command of a shell line, without quotes and redirections. [source] is the command that a pipe reads from. */
internal class ShellCommand(val words: List<String>, private val source: ShellCommand? = null) {
    /** Its here-document. */
    var document: String? = null

    /** What it reads, as far as the text shows it. */
    val input: String? get() = document ?: source?.output

    private val output get() = when (words.first()) {
        "echo", "printf" -> words.drop(1).joinToString(" ")
        "cat" -> input
        else -> null
    }
}

/** Every command that a shell would run for [text], also the ones inside `$(...)`, backquotes and brackets. */
internal fun shellCommands(text: String): List<ShellCommand> = ShellReader(text).read()

/** A command inside a command inside a command, and so on. Nobody writes that by hand. */
internal class NestedTooDeeplyException : Exception("This command is nested too deeply to check. Split it.")

internal const val DEEPEST = 60

internal val assignment = Regex("([A-Za-z_][A-Za-z0-9_]*)\\+?=(.*)", RegexOption.DOT_MATCHES_ALL)
internal val reserved = setOf("if", "then", "elif", "else", "while", "until", "do", "!", "{", "}")

/** They set variables. */
internal val setters = setOf("export", "declare", "typeset", "readonly", "local")

/** `$NAME`, `${NAME}` or `${NAME:-default}`. */
private val variable = Regex("\\$(?:([A-Za-z_][A-Za-z0-9_]*)|\\{([A-Za-z_][A-Za-z0-9_]*)(?::?[-=]([^}]*))?})")
private const val LONGEST_VALUE = 1_000

private class ShellReader(private val text: String) {
    private class HereDocument(val end: String, val stripTabs: Boolean, val isText: Boolean, val part: Part)

    /** The command that is being read. */
    private class Part(val source: ShellCommand? = null) {
        val words = mutableListOf<String>()
        var word: StringBuilder? = null
        var quoted = false
        var next = Next.WORD
        var command: ShellCommand? = null

        fun add(char: Char) {
            (word ?: StringBuilder().also { word = it }).append(char)
        }
    }

    private enum class Next { WORD, FILE, DOCUMENT, INDENTED_DOCUMENT }

    private val commands = mutableListOf<ShellCommand>()
    private val documents = mutableListOf<HereDocument>()
    private val values = mutableMapOf<String, String>()
    private var position = 0
    private var depth = 0

    fun read(): List<ShellCommand> {
        readUntil(null)
        return commands
    }

    /** Only what `$(...)` and backquotes run, as in a here-document. */
    fun readSubstitutions(): List<ShellCommand> {
        val ignored = Part()
        while (position < text.length) if (text[position] == '\\') position += 2 else if (!readSubstitution(ignored)) position++
        return commands
    }

    private fun startsWith(prefix: String) = text.startsWith(prefix, position)

    /** Reads commands up to [end], which is a closing bracket, or to the end of the text. */
    private fun readUntil(end: Char?) {
        if (depth++ == DEEPEST) throw NestedTooDeeplyException()
        readCommands(end)
        depth--
    }

    private fun readCommands(end: Char?) {
        var part = Part()
        fun finish(keep: Boolean = true, pipe: Boolean = false) {
            endWord(part)
            if (keep && part.words.isNotEmpty()) commands += command(part).also { part.command = it }
            part = Part(part.command.takeIf { pipe })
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
                startsWith("||") -> {
                    position += 2
                    finish()
                }
                char == '|' -> {
                    position += if (startsWith("|&")) 2 else 1
                    finish(pipe = true)
                }
                char == ';' -> {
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
                startsWith("((") && sumEnd(position) != null -> position = sumEnd(position)!!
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

    /** Puts in the values that the text itself gives to variables, and remembers the ones that this command sets. */
    private fun command(part: Part): ShellCommand {
        val words = part.words.map { word ->
            variable.replace(word) { match -> values[match.groupValues[1] + match.groupValues[2]] ?: match.groups[3]?.value ?: match.value }
        }
        val settings = words.dropWhile { it in reserved || it in setters }
        if (settings.all(assignment::matches)) {
            settings.mapNotNull(assignment::matchEntire).filter { it.groupValues[2].length <= LONGEST_VALUE }.forEach { values[it.groupValues[1]] = it.groupValues[2] }
        }
        return ShellCommand(words, part.source)
    }

    private fun endWord(part: Part) {
        val word = part.word?.toString() ?: return
        val quoted = part.quoted
        part.word = null
        part.quoted = false
        when (part.next) {
            Next.WORD -> part.words += word
            Next.FILE -> Unit
            Next.DOCUMENT -> documents += HereDocument(word, stripTabs = false, quoted, part)
            Next.INDENTED_DOCUMENT -> documents += HereDocument(word, stripTabs = true, quoted, part)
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
            document.part.command?.document = body.toString()
            if (!document.isText) commands += ShellReader(body.toString()).readSubstitutions()
        }
        documents.clear()
    }

    /** Reads one character, one quoted text or one `$(...)` of a word. */
    private fun readPart(part: Part) {
        val char = text[position]
        if (char in "\\'\"") part.quoted = true
        when {
            startsWith("$'") -> {
                position += 2
                part.word = part.word ?: StringBuilder()
                while (position < text.length && text[position] != '\'') {
                    if (text[position] == '\\') position++
                    text.getOrNull(position++)?.let(part::add)
                }
                position++
            }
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

    /** Where the `((...))` at [start] ends, or null when the brackets are two shells. */
    private fun sumEnd(start: Int): Int? {
        var open = 0
        for (index in start until text.length) when (text[index]) {
            '(' -> open++
            ')' -> if (--open == 1) return (index + 2).takeIf { text.getOrNull(index + 1) == ')' }
        }
        return null
    }

    /** Reads the commands of a `$(...)` or of backquotes. False when there is none here. */
    private fun readSubstitution(part: Part): Boolean {
        when {
            startsWith("$((") && sumEnd(position + 1) != null -> {
                part.add('0')
                position = sumEnd(position + 1)!!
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
