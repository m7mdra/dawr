package dawr.core

/**
 * The line without the keys of leases, passwords and tokens that it can recognize. Every agent can read the events, so
 * it rather hides too much.
 */
internal fun hideSecrets(line: String): String {
    val hidden = SecretFinder(line).find()
    val shown = StringBuilder()
    var position = 0
    while (position < line.length) {
        val start = hidden.nextSetBit(position).takeIf { it >= 0 } ?: line.length
        shown.append(line, position, start)
        if (start < line.length) shown.append("***")
        position = hidden.nextClearBit(start)
    }
    return shown.toString()
}

/** As a shell would read it. */
fun shellLine(words: List<String>): String = words.joinToString(" ") { if (plain.matches(it)) it else quoted(it) }

internal fun quoted(word: String) = "'" + word.replace("'", "'\\''") + "'"

private val plain = Regex("[A-Za-z0-9_./:=@%+,{}-]+")

internal const val SECRET_NAME = "(?:passw(?:or)?d|passcode|passphrase|pwd|secret|token|credentials?|(?:api|access|private)[-_]?key|(?<![A-Za-z])pin(?![A-Za-z]))"

/** What is hidden already, a quoted string inside a quoted command, and other quoted strings. */
private const val QUOTED = """\*{3}(?=[\s"'`,;|&)}]|$)|'\\''[^']*'\\''|\\"[^"]*"|"(?:[^"\\]++|\\.){0,50}+"|'(?:[^']++|'\\''){0,50}+'|["'][^"']*"""

/** A backslash takes the next letter with it, as in `two\ words`. */
private const val VALUE = """(?:$QUOTED|(?=[^\s"'`;|)])[^\s"'`;|)\\]*+(?:\\.[^\s"'`;|)\\]*+){0,50}+)"""
private const val TYPED_WORD = """(?=[^\s"'`;|&])[^\s"'`;|&\\]*+(?:\\.[^\s"'`;|&\\]*+){0,50}+"""
private const val TYPED = """(?:$QUOTED|$TYPED_WORD(?:\s+$TYPED_WORD){0,200}+)"""

/** It hides what follows its first group, without the last [kept] letters. The limits in the patterns keep them fast on a long line. */
internal class SecretPattern(pattern: String, private val kept: Int = 0) {
    private val regex = Regex(pattern)

    fun find(text: String, hide: (Int, Int) -> Unit) = regex.findAll(text).forEach { match ->
        hide(match.groups.elementAtOrNull(1)?.range?.last?.plus(1) ?: match.range.first, match.range.last + 1 - kept)
    }
}

internal val secretPatterns = listOf(
    // The key of a lease or a ticket.
    SecretPattern("""(?<!\d)(\d+-)[a-z0-9]{8}(?![a-z0-9])"""),
    SecretPattern("""\b(?:gh[pousr]_|github_pat_|sk-|xox[abprs]-|AKIA|AIza|eyJ)[A-Za-z0-9._-]{10,}"""),
    SecretPattern("""(://)[^\s/@:"']*:[^\s/@"']*@""", kept = 1),
    SecretPattern("""(?i)(\bauthorization:\s*)[^"'`\n]+"""),
    SecretPattern("""(?i)(\bbearer\s+)[A-Za-z0-9._~+/=-]{8,}"""),
    // An argument in quotes, such as '--password=a b'.
    SecretPattern("""(?i)('[\w.-]{0,60}$SECRET_NAME[\w.-]{0,60}=)(?:[^']++|'\\''){0,50}+'""", kept = 1),
    SecretPattern("""(?i)($SECRET_NAME[\w.-]{0,60}(?:=|\\?["']\s*:\s*|:\s+))$VALUE"""),
    SecretPattern("""(?i)((?<![^\s"'])--?[\w.-]{0,60}$SECRET_NAME\s+)(?!-)$VALUE"""),
    SecretPattern("""(?i)((?<![^\s"'])--?[a-z-]{0,20}pass(?:=|\s+))(?!-)$VALUE"""),
    SecretPattern("""(\b[A-Z_]{0,30}PASS=)$VALUE"""),
    SecretPattern("""((?<![^\s"'])(?:-u|--user)[ =]["']?(?!-)[^\s:"']{1,60}:)[^\s"']+"""),
    SecretPattern("""(\bsshpass\s+-p\s*)$VALUE"""),
    SecretPattern("""(\blocksettings\s+[a-z-]{1,30}\s+--old\s+)$VALUE"""),
    SecretPattern("""(\blocksettings\s+set-(?:pin|password|pattern)\s+(?:--old\s+$VALUE\s+)?)(?!-)$VALUE"""),
    // The extras of `am`, such as -e password X.
    SecretPattern("""(?i)((?<![^\s"'])(?:-e|--es)\s+[\w.-]{0,60}$SECRET_NAME[\w.-]{0,60}\s+)$VALUE"""),
    SecretPattern("""(\b(?:input\s+(?:-d\s+\d+\s+)?(?:[a-z]+\s+)?|ui\s+)text\s+)$TYPED"""),
)
