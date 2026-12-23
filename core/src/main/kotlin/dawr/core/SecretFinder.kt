package dawr.core

import java.util.BitSet

/**
 * Finds the passwords, logins and typed text in a [line]. It reads the line in several ways: with the patterns, as a
 * shell would, and again from the start of each line in it. All of them only add marks, so one that goes wrong shows nothing.
 */
internal class SecretFinder(private val line: String) {
    private val marks = BitSet()

    /** How many letters it reads at most, in the usual way and from the start of each line. */
    private var room = ROOM_PER_LETTER * line.length
    private var extraRoom = EXTRA_ROOM_PER_LETTER * line.length + LEAST_ROOM

    fun find(): BitSet {
        read(ShellText(line, IntArray(line.length) { it }), 0, isExtra = false)
        return marks
    }

    private fun read(text: ShellText, depth: Int, isExtra: Boolean) {
        if (isExtra) extraRoom -= text.length else room -= text.length
        if (depth > DEEPEST_TEXT || room < 0 || isExtra && extraRoom < 0) {
            // An extra reading often starts inside a quote, so it says little about how deep the text is.
            return if (isExtra) Unit else hide(text, 0, text.length)
        }
        secretPatterns.forEach { it.find(text.letters) { from, to -> hide(text, from, to) } }
        readWords(text, skipComments = true, depth, isExtra)
        // An apostrophe in a comment or a here-document can move the place where a word ends.
        if (text.letters.any { it == '\n' || it == '#' }) text.fromEachLine().forEach { readWords(it, skipComments = false, depth, isExtra = true) }
    }

    private fun readWords(text: ShellText, skipComments: Boolean, depth: Int, isExtra: Boolean) {
        val reader = ShellTextReader(text, skipComments)
        reader.commands().forEach { words ->
            findSecrets(words, text)
            // A command inside a word, as in `sh -c "..."`.
            words.filter { it.isQuoted && it.value.letters.any(Char::isWhitespace) }.forEach { read(it.value, depth + 1, isExtra) }
        }
        reader.substitutions.forEach { read(it, depth + 1, isExtra) }
        reader.unfinished?.let { read(it, depth + 1, isExtra = true) }
    }

    private fun findSecrets(words: List<ShellWord>, text: ShellText) {
        val values = words.map { it.value.letters }
        words.forEachIndexed { index, word ->
            val before = values.subList(0, index)
            if (typesText(before)) return hide(text, word.start, words.last().end)
            if (takesSecret(before) && !word.value.letters.startsWith("-")) hide(text, word.start, word.end)
            secretStart(values[index], before.lastOrNull())?.let { hide(word.value, it, word.value.length) }
        }
    }

    private fun hide(text: ShellText, from: Int, to: Int) {
        if (from < to) marks.set(text.places[from], text.places[to - 1] + 1)
    }
}

/** Where the secret starts in a [word] such as `NAME=value`, or in a login. */
private fun secretStart(word: String, last: String?): Int? {
    val name = word.substringBefore('=', "")
    return when {
        name.length in 1..LONGEST_NAME && settingName.matches(name) && (secretName.containsMatchIn(name) || passName.matches(name)) -> name.length + 1
        word.startsWith("--user=") || word.startsWith("-u") || last != null && loginOption.matches(last) && word.take(1) !in setOf("-", "+") -> word.indexOf(':').takeIf { it >= 0 }?.plus(1)
        else -> null
    }
}

/** Whether the word after [before] is a secret. */
private fun takesSecret(before: List<String>): Boolean {
    val last = before.lastOrNull()?.takeIf { it.length <= LONGEST_NAME } ?: return false
    val option = before.getOrNull(before.size - 2)
    return when {
        last.startsWith("-") && '=' !in last && (endsWithSecret.containsMatchIn(last) || passName.matches(last)) -> true
        last == "-p" -> option?.substringAfterLast('/') == "sshpass"
        // The extras of `am`, such as --es password X.
        option == "-e" || option == "--es" -> '=' !in last && secretName.containsMatchIn(last)
        "locksettings" !in before.takeLast(LOCK_WORDS) -> false
        else -> last == "--old" || last in lockCommands || option == "--old" && before.getOrNull(before.size - 3) in lockCommands
    }
}

/** `input text`, with a source or a display in between, and `ui text`. */
private fun typesText(before: List<String>) = before.lastOrNull() == "text" &&
    (before.getOrNull(before.size - 2) == "ui" || before.takeLast(INPUT_WORDS).any { it.substringAfterLast('/') == "input" })

private const val ROOM_PER_LETTER = 20
private const val EXTRA_ROOM_PER_LETTER = 4
private const val LEAST_ROOM = 100_000
private const val DEEPEST_TEXT = 10
private const val LONGEST_NAME = 120
private const val INPUT_WORDS = 5
private const val LOCK_WORDS = 4
private val settingName = Regex("[\\w.-]+")
private val secretName = Regex("(?i)$SECRET_NAME")
private val endsWithSecret = Regex("(?i)$SECRET_NAME$")
private val passName = Regex("(?i)--?[a-z-]*pass|(?-i)[A-Z_]*PASS")
private val lockCommands = setOf("set-pin", "set-password", "set-pattern")

/** Letters can stand together, as in `curl -su`. */
private val loginOption = Regex("-[A-Za-z]{0,9}u|--user")
