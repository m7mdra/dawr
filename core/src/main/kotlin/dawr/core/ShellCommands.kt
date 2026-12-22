package dawr.core

/** One command of a shell line, without quotes and redirections. [source] is the command that a pipe reads from. */
internal class ShellCommand(val words: List<String>, private val source: ShellCommand? = null) {
    /** Its here-document. */
    var document: String? = null

    /** What it reads, as far as the text shows it. */
    val input: String? get() = document ?: source?.output

    private val program get() = words.dropWhile { it in reserved }

    private val output get() = when (program.firstOrNull()) {
        "echo", "printf" -> program.drop(1).joinToString(" ")
        "cat" -> input
        else -> null
    }

    /** What `$(...)` stands for with this command in it: its output, or the tool that it looks up, as in `which adb`. */
    val result: String? get() = output ?: program.lastOrNull()?.takeIf { looksUp() } ?: program.drop(1).lastOrNull { !startsTool() && deviceTool(toolName(it)) != null }

    private fun startsTool() = toolName(program.first()).let { it in launchers || isWrapper(it) }

    private fun looksUp() = when (program.first()) {
        "which", "whence", "type" -> true
        "command" -> "-v" in program
        "xcrun" -> program.any { it in findOptions }
        else -> false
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

/** `$NAME`, `${NAME}`, `${NAME[@]}`, `${NAME:-default}` or `${NAME}` with another operator. Of nested ones it is the inner one. */
private val variable = Regex("\\$(?:([A-Za-z_]\\w*)|\\{([A-Za-z_]\\w*)(?:\\[[^]{}]*])?(?::?[-=]([^{}]*+)|[^\\w{}\\[][^{}]*+)?})")
private const val NESTED_DEFAULTS = 5
private const val LONGEST_VALUE = 1_000

/** Values can make a short text very long. */
private const val LONGEST_EXPANSION = 100_000

private class ShellReader(private val text: String, private var depth: Int = 0) {
    private class HereDocument(val end: String, val stripTabs: Boolean, val isText: Boolean, val part: Part)

    /** The command that is being read. */
    private class Part(val source: ShellCommand? = null) {
        val words = mutableListOf<String>()
        var word: StringBuilder? = null
        var quoted = false
        var braces = 0
        var next = Next.WORD
        var command: ShellCommand? = null

        fun add(char: Char) {
            (word ?: StringBuilder().also { word = it }).append(char)
        }

        fun add(text: String) {
            (word ?: StringBuilder().also { word = it }).append(text)
        }

        /** `NAME=` in front of the bracket of an array. */
        fun startsArray() = !quoted && next == Next.WORD && word?.let(assignment::matchEntire)?.groupValues?.get(2) == ""
    }

    private enum class Next { WORD, FILE, DOCUMENT, INDENTED_DOCUMENT }

    private val commands = mutableListOf<ShellCommand>()
    private val documents = mutableListOf<HereDocument>()
    private val values = mutableMapOf<String, String>()
    private var position = 0
    private var room = LONGEST_EXPANSION

    fun read(): List<ShellCommand> {
        readUntil(null)
        return commands
    }

    /** Only what `$(...)` and backquotes run, as in a here-document. */
    fun readSubstitutions(): List<ShellCommand> {
        readSubstitutions(text.length)
        return commands
    }

    private fun readSubstitutions(end: Int) = nested {
        val ignored = Part()
        while (position < end) if (text[position] == '\\') position += 2 else if (!readSubstitution(ignored)) position++
    }

    private fun startsWith(prefix: String) = text.startsWith(prefix, position)

    private fun <T> nested(read: () -> T): T {
        if (depth++ == DEEPEST) throw NestedTooDeeplyException()
        return read().also { depth-- }
    }

    /** Reads commands up to [end], which is a closing bracket, or to the end of the text. Returns them without the ones inside them. */
    private fun readUntil(end: Char?): List<ShellCommand> = nested { readCommands(end) }

    private fun readCommands(end: Char?): List<ShellCommand> {
        val outer = mutableListOf<ShellCommand>()
        var part = Part()
        fun finish(keep: Boolean = true, pipe: Boolean = false) {
            endWord(part)
            if (keep && part.words.isNotEmpty()) part.command = command(part).also { commands += it }.also { outer += it }
            part = Part(part.command.takeIf { pipe })
        }
        while (position < text.length) {
            val char = text[position]
            when {
                part.braces > 0 || startsWith("\${") -> readBraces(part)
                char == end -> {
                    position++
                    finish()
                    return outer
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
                char == '(' && part.startsArray() -> readArray(part)
                char == '(' -> sumEnd(position)?.let(::readSubstitutions) ?: run {
                    position++
                    finish()
                    outer += readUntil(')')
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
        return outer
    }

    /** Puts in the values that the text itself gives to variables, and remembers the ones that this command sets. */
    private fun command(part: Part): ShellCommand {
        val words = part.words.map(::expand)
        val settings = words.dropWhile { it in reserved }
        if (settings.firstOrNull() in setters || settings.all(assignment::matches)) settings.forEach(::remember)
        return ShellCommand(words, part.source)
    }

    private fun remember(setting: String) {
        val (name, added) = assignment.matchEntire(setting)?.destructured ?: return
        val value = if (setting.startsWith("$name+")) values[name].orEmpty() + added else added
        if (value.length <= LONGEST_VALUE && namesProgram(value)) values[name] = value else values -= name
    }

    /** Without this the name of the variable says more, as in `ADB=$(find-it)`. */
    private fun namesProgram(value: String): Boolean {
        val program = value.trim().substringBefore(' ')
        return '$' !in program.substringAfterLast('/') || deviceTool(toolName(program)) != null
    }

    private fun expand(word: String): String {
        var result = word
        repeat(NESTED_DEFAULTS) {
            val before = result
            result = variable.replace(before) { match -> valueOf(match, before.getOrNull(match.range.last + 1)) }
            if (result == before) return result
        }
        return result
    }

    private fun valueOf(match: MatchResult, next: Char?): String {
        val name = match.groupValues[1] + match.groupValues[2]
        val value = values[name]?.takeIf { it.length <= room }?.also { room -= it.length } ?: match.groups[3]?.value
        return value ?: if (next != null && (next.isLetterOrDigit() || next == '_')) match.value else "$$name"
    }

    private fun endWord(part: Part) {
        val word = part.word?.toString() ?: return
        val quoted = part.quoted
        part.word = null
        part.quoted = false
        part.braces = 0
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
            if (!document.isText) commands += ShellReader(body.toString(), depth).readSubstitutions()
        }
        documents.clear()
    }

    /** Reads one step of a `${...}`. Blanks and separators in there belong to the word. */
    private fun readBraces(part: Part) {
        val char = text[position]
        when {
            startsWith("\${") -> {
                part.braces++
                part.add("\${")
                position += 2
            }
            char == '}' || char.isWhitespace() -> {
                if (char == '}') part.braces--
                part.add(char)
                position++
            }
            else -> readPart(part)
        }
    }

    /** Reads the words of `NAME=(...)`. They are the value of the variable, and nothing runs. */
    private fun readArray(part: Part) {
        val items = Part()
        position++
        while (position < text.length && text[position] != ')') {
            val char = text[position]
            when {
                char.isWhitespace() -> {
                    position++
                    endWord(items)
                }
                char == '#' && items.word == null -> position = text.indexOf('\n', position).takeIf { it >= 0 } ?: text.length
                else -> readPart(items)
            }
        }
        position++
        endWord(items)
        // The space keeps the words apart from the ones that `+=` finds.
        items.words.forEach { part.add(" $it") }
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

    /** Where the `((...))` at [start] ends, or null when there is none, or when the brackets are two shells. */
    private fun sumEnd(start: Int): Int? {
        if (!text.startsWith("((", start)) return null
        var open = 0
        for (index in start until text.length) when (text[index]) {
            '(' -> open++
            ')' -> if (--open == 1) return (index + 2).takeIf { text.getOrNull(index + 1) == ')' }
        }
        return null
    }

    /** Reads the commands of a `$(...)` or of backquotes. False when there is none here. */
    private fun readSubstitution(part: Part): Boolean {
        val sumEnd = if (startsWith("$")) sumEnd(position + 1) else null
        when {
            sumEnd != null -> {
                part.add('0')
                position += 3
                readSubstitutions(sumEnd)
            }
            startsWith("$(") -> {
                position += 2
                part.add(resultOf(readUntil(')')))
            }
            startsWith("`") -> {
                val end = text.indexOf('`', position + 1).takeIf { it >= 0 } ?: text.length
                val inside = ShellReader(text.substring(position + 1, end), depth).read()
                commands += inside
                part.add(resultOf(inside))
                position = end + 1
            }
            else -> return false
        }
        return true
    }

    /** A `$` stands for a result that the text does not show. */
    private fun resultOf(inside: List<ShellCommand>) = inside.firstNotNullOfOrNull { command -> command.result?.takeIf { it.isNotBlank() } } ?: "$"
}
