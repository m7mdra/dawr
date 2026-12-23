package dawr.core

/**
 * The command as a shell would read it, without the passwords, logins and typed text in it. It works on the words, also
 * on those of a command inside a word, as in `sh -c "..."`, because quotes inside quotes hide where a value ends.
 */
fun shownLine(words: List<String>): String = hideSecrets(hideInWords(words).joinToString(" ", transform = ::typed))

internal fun hideInWords(words: List<String>, depth: Int = 0): List<String> {
    val shown = mutableListOf<String>()
    for ((index, word) in words.withIndex()) {
        val before = words.subList(0, index)
        if (typesText(before)) return shown + HIDDEN
        shown += when {
            takesSecret(before) && !word.startsWith("-") -> HIDDEN
            before.lastOrNull() in loginOptions && !word.startsWith("-") -> hideLogin(word)
            else -> hideInWord(word) ?: if (word.any(Char::isWhitespace)) hideInText(word, depth + 1) else word
        }
    }
    return shown
}

/** `NAME=value`, or a login that is part of its option. */
private fun hideInWord(word: String): String? {
    val name = word.substringBefore('=', "")
    return when {
        name.length in 1..LONGEST_NAME && settingName.matches(name) && namesSecret(name) -> "$name=$HIDDEN"
        word.startsWith("--user=") || word.startsWith("-u") -> hideLogin(word).takeIf { it != word }
        else -> null
    }
}

private fun hideLogin(word: String) = if (':' in word) word.substringBefore(':') + ":$HIDDEN" else word

private fun namesSecret(name: String) = secretName.containsMatchIn(name) || passName.matches(name)

/** Whether the word after [before] is a secret. */
private fun takesSecret(before: List<String>): Boolean {
    val last = before.lastOrNull() ?: return false
    val option = before.getOrNull(before.size - 2)
    return when {
        last.length > LONGEST_NAME -> false
        last.startsWith("-") && '=' !in last && (endsWithSecret.containsMatchIn(last) || passName.matches(last)) -> true
        last == "-p" -> option?.substringAfterLast('/') == "sshpass"
        // The extras of `am`, such as --es password X.
        option == "-e" || option == "--es" -> secretName.containsMatchIn(last) && '=' !in last
        "locksettings" in before.takeLast(LOCK_WORDS) -> last == "--old" || last in lockCommands || before.getOrNull(before.size - 3) in lockCommands && option == "--old"
        else -> false
    }
}

/** `input text`, with a source or a display in between, and `ui text`. */
private fun typesText(before: List<String>) = before.lastOrNull() == "text" &&
    (before.getOrNull(before.size - 2) == "ui" || before.takeLast(INPUT_WORDS).any { it.substringAfterLast('/') == "input" })

/** Changes only the words with a secret, so that the rest stays as it was typed. */
private fun hideInText(text: String, depth: Int): String {
    if (depth > DEEPEST_TEXT) return HIDDEN
    val result = StringBuilder()
    var copied = 0
    for (command in commandsIn(text)) {
        val shown = hideInWords(command.map { it.value }, depth)
        command.forEachIndexed { index, word ->
            if (index < shown.size && shown[index] == word.value) return@forEachIndexed
            result.append(text, copied, word.start)
            // Of typed text only the first word is left.
            if (index < shown.size) result.append(typed(shown[index])) else result.setLength(result.trimEnd().length)
            copied = word.end
        }
    }
    return result.append(text, copied, text.length).toString()
}

private class TextWord(val value: String, val start: Int, val end: Int)

private fun commandsIn(text: String): List<List<TextWord>> {
    val commands = mutableListOf(mutableListOf<TextWord>())
    var position = 0
    while (position < text.length) when {
        text[position] in separators -> {
            position++
            commands += mutableListOf<TextWord>()
        }
        text[position].isWhitespace() -> position++
        else -> commands.last() += wordAt(text, position).also { position = it.end }
    }
    return commands
}

private fun wordAt(text: String, start: Int): TextWord {
    val value = StringBuilder()
    var position = start
    var quote: Char? = null
    while (position < text.length) {
        val char = text[position]
        when {
            char == quote -> quote = null
            quote == null && (char.isWhitespace() || char in separators) -> break
            quote == null && (char == '\'' || char == '"') -> quote = char
            char == '\\' && (quote == null || quote == '"' && text.getOrNull(position + 1) in escapedInQuotes) -> text.getOrNull(++position)?.let(value::append)
            else -> value.append(char)
        }
        position++
    }
    return TextWord(value.toString(), start, minOf(position, text.length))
}

private fun typed(word: String) = if (plain.matches(word.replace(HIDDEN, "x"))) word else quoted(word)

internal fun quoted(word: String) = "'" + word.replace("'", "'\\''") + "'"

private const val HIDDEN = "***"
private const val LONGEST_NAME = 120
private const val DEEPEST_TEXT = 5
private const val INPUT_WORDS = 5
private const val LOCK_WORDS = 4
private const val separators = "\n;|&()<>`"
private val escapedInQuotes = setOf('"', '\\', '$', '`')
private val plain = Regex("[A-Za-z0-9_./:=@%+,{}-]+")
private val settingName = Regex("[\\w.-]+")
private val secretName = Regex("(?i)$SECRET_NAME")
private val endsWithSecret = Regex("(?i)$SECRET_NAME$")
private val passName = Regex("(?i)--?[a-z-]*pass|(?-i)[A-Z_]*PASS")
private val loginOptions = setOf("-u", "--user")
private val lockCommands = setOf("set-pin", "set-password", "set-pattern")
