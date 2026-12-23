package dawr.core

/** A text with the place of each letter in the line that it comes from. */
internal class ShellText(val letters: String, val places: IntArray) {
    val length get() = letters.length

    fun part(from: Int, to: Int) = ShellText(letters.substring(from, to), places.copyOfRange(from, to))

    /** Each line with the ones after it, because a quote can go on there. */
    fun fromEachLine(): List<ShellText> {
        val starts = listOf(0) + letters.indices.filter { letters[it] == '\n' }.map { it + 1 }
        return starts.mapIndexed { index, start -> part(start, minOf(starts.getOrNull(index + LINES_TOGETHER) ?: length, start + LONGEST_LINES).coerceAtLeast(endOfLine(start))) }
    }

    private fun endOfLine(start: Int) = letters.indexOf('\n', start).takeIf { it >= 0 } ?: length
}

/** A word that stands from [start] to [end]. Its [value] has no quotes. */
internal class ShellWord(val value: ShellText, val start: Int, val end: Int, val isQuoted: Boolean)

/**
 * Reads the words of a shell text and remembers where they stand. [ShellCommand] forgets that, because it says what runs.
 * A quote or bracket that nothing closes is an ordinary letter.
 */
internal class ShellTextReader(private val source: ShellText, private val skipComments: Boolean) {
    /** The commands inside each `$(...)`. */
    val substitutions = mutableListOf<ShellText>()

    /** What follows a `$(` that nothing closes. */
    var unfinished: ShellText? = null
        private set

    private val text = source.letters
    private var position = 0

    /** What nothing closes. There is no second search for the end, because it would take long in a long text. */
    private val unclosed = mutableSetOf<Char>()

    fun commands(): List<List<ShellWord>> {
        val commands = mutableListOf(mutableListOf<ShellWord>())
        while (position < text.length) {
            val joined = joinedLine(position)
            when {
                joined > 0 -> position += joined
                text[position] in separators -> {
                    position++
                    commands += mutableListOf<ShellWord>()
                }
                text[position].isWhitespace() -> position++
                skipComments && text[position] == '#' -> position = text.indexOf('\n', position).takeIf { it >= 0 } ?: text.length
                else -> commands.last() += word()
            }
        }
        return commands
    }

    private fun word(): ShellWord {
        val start = position
        val value = Letters()
        var quoted = false
        while (position < text.length && !endsWord(position)) {
            val joined = joinedLine(position)
            val quote = quoteAt(position)
            val end = if (quote == null) -1 else endOfQuote(quote, position + quote.length)
            val inside = if (quote == null && text.startsWith("$(", position)) endOfCommand(position) else -1
            when {
                joined > 0 -> position += joined
                inside > 0 -> readSubstitution(inside, value)
                quote != null && end >= 0 -> {
                    quoted = true
                    position += quote.length
                    readQuoted(quote, end, value)
                    position = end + 1
                }
                // This quote can belong to an outer text.
                quote != null && position > start && (position + 1 == text.length || endsWord(position + 1)) -> break
                else -> {
                    if (text[position] == '\\' && position + 1 < text.length) {
                        quoted = true
                        position++
                    }
                    value.add(position++)
                }
            }
        }
        return ShellWord(value.toText(), start, position, quoted)
    }

    private fun endsWord(index: Int) = text[index].isWhitespace() || text[index] in separators

    private fun quoteAt(index: Int) = when {
        text[index] == '\'' -> "'"
        text[index] == '"' -> "\""
        text.startsWith("$'", index) -> "$'"
        else -> null
    }

    private fun readQuoted(quote: String, end: Int, value: Letters) {
        while (position < end) {
            val inside = if (quote == "\"" && text.startsWith("$(", position)) endOfCommand(position) else -1
            val joined = if (quote == "\"") joinedLine(position) else 0
            when {
                inside in 1..<end -> readSubstitution(inside, value)
                joined > 0 -> position += joined
                else -> {
                    if (quote != "'" && text[position] == '\\' && position + 1 < end && (quote == "$'" || text[position + 1] in escapedInQuotes)) position++
                    value.add(position++)
                }
            }
        }
    }

    private fun readSubstitution(end: Int, value: Letters) {
        substitutions += source.part(position + 2, end)
        while (position <= end) value.add(position++)
    }

    private fun endOfQuote(quote: String, from: Int): Int {
        val last = quote.last()
        if (last in unclosed && quote != "$'") return -1
        if (quote == "'") return text.indexOf('\'', from).also { if (it < 0) unclosed += last }
        var index = from
        while (index < text.length) {
            val inside = if (quote == "\"" && text.startsWith("$(", index)) endOfCommand(index) else -1
            when {
                inside > 0 -> index = inside
                text[index] == '\\' -> index++
                text[index] == last -> return index
            }
            index++
        }
        unclosed += last
        return -1
    }

    /** Where the `$(...)` at [start] ends. The quotes in there are its own. */
    private fun endOfCommand(start: Int): Int {
        if ('(' in unclosed) return -1
        val open = ArrayDeque(listOf('('))
        var index = start + 2
        while (index < text.length) {
            val char = text[index]
            when {
                char == '\\' -> index++
                char == '#' && open.last() == '(' && (text[index - 1].isWhitespace() || text[index - 1] in separators) -> index = text.indexOf('\n', index).takeIf { it >= 0 } ?: text.length
                char == '"' -> if (open.last() == '"') open.removeLast() else open.addLast('"')
                text.startsWith("$(", index) -> {
                    open.addLast('(')
                    index++
                }
                open.last() == '"' -> Unit
                char == '\'' -> index = text.indexOf('\'', index + 1).takeIf { it >= 0 } ?: index
                char == '(' -> open.addLast('(')
                char == ')' -> {
                    open.removeLast()
                    if (open.isEmpty()) return index
                }
            }
            index++
        }
        unclosed += '('
        unfinished = source.part(start + 2, text.length)
        return -1
    }

    /** The length of a backslash at the end of a line, or 0. The shell reads over it. */
    private fun joinedLine(index: Int) = when {
        text[index] != '\\' -> 0
        text.startsWith("\\\n", index) -> 2
        text.startsWith("\\\r\n", index) -> 3
        else -> 0
    }

    private inner class Letters {
        private val letters = StringBuilder()
        private var places = IntArray(16)

        fun add(index: Int) {
            if (letters.length == places.size) places = places.copyOf(places.size * 2)
            places[letters.length] = source.places[index]
            letters.append(text[index])
        }

        fun toText() = ShellText(letters.toString(), places.copyOf(letters.length))
    }
}

private const val LINES_TOGETHER = 6
private const val LONGEST_LINES = 2_000
private const val separators = "\n;|&()<>`"
private val escapedInQuotes = setOf('"', '\\', '$', '`')
