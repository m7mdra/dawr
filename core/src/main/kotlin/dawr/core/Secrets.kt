package dawr.core

/**
 * The line without the keys of leases, passwords and tokens that it can recognize. Every agent can read the events, so
 * it rather hides too much. The limits in the patterns keep them fast on a long line.
 */
internal fun hideSecrets(line: String) = hidden.fold(line) { text, (secret, shown) -> secret.replace(text, shown) }

/** As a shell would read it. */
fun shellLine(words: List<String>): String = words.joinToString(" ") { if (plain.matches(it)) it else quoted(it) }

internal fun quoted(word: String) = "'" + word.replace("'", "'\\''") + "'"

private val plain = Regex("[A-Za-z0-9_./:=@%+,{}-]+")

private const val NAME = "(?:passw(?:or)?d|passcode|passphrase|pwd|secret|token|credentials?|(?:api|access|private)[-_]?key|(?<![A-Za-z])pin(?![A-Za-z]))"

/** What is hidden already, a quoted string inside a quoted command, and other quoted strings. */
private const val QUOTED = """\*{3}(?=[\s"'`,;|&)}]|$)|'\\''[^']*'\\''|\\"[^"]*"|"(?:[^"\\]++|\\.){0,50}+"|'(?:[^']++|'\\''){0,50}+'|["'][^"']*"""

/** A backslash takes the next letter with it, as in `two\ words`. */
private const val VALUE = """(?:$QUOTED|(?=[^\s"'`;|)])[^\s"'`;|)\\]*+(?:\\.[^\s"'`;|)\\]*+){0,50}+)"""
private const val REST = """(?:[^']++|'\\''){0,50}+"""
private const val TYPED_WORD = """(?=[^\s"'`;|&])[^\s"'`;|&\\]*+(?:\\.[^\s"'`;|&\\]*+){0,50}+"""
private const val TYPED = """(?:$QUOTED|$TYPED_WORD(?:\s+$TYPED_WORD){0,200}+)"""

private val hidden = listOf(
    // The key of a lease or a ticket.
    """(?<!\d)(\d+)-[a-z0-9]{8}(?![a-z0-9])""" to "$1-***",
    """\b(?:gh[pousr]_|github_pat_|sk-|xox[abprs]-|AKIA|AIza|eyJ)[A-Za-z0-9._-]{10,}""" to "***",
    """://[^\s/@:"']*:[^\s/@"']*@""" to "://***@",
    """(?i)(\bauthorization:\s*)[^"'`\n]+""" to "$1***",
    """(?i)(\bbearer\s+)[A-Za-z0-9._~+/=-]{8,}""" to "$1***",
    // An argument in quotes, such as '--password=a b'.
    """(?i)('[\w.-]{0,60}$NAME[\w.-]{0,60}=)$REST'""" to "$1***'",
    """(?i)('--?[a-z-]{0,20}pass=)$REST'""" to "$1***'",
    """('[A-Z_]{0,30}PASS=)$REST'""" to "$1***'",
    """((?:(?<![^\s"'])(?:-u|--user)[ =]'|'--user=)[^\s:"']{1,60}:)$REST'""" to "$1***'",
    """((?<![^\s"'])(?:-u|--user)[ =]"[^\s:"']{1,60}:)[^"]+""" to "$1***",
    """(?i)($NAME[\w.-]{0,60}(?:=|\\?["']\s*:\s*|:\s+))$VALUE""" to "$1***",
    """(?i)((?<![^\s"'])--?[\w.-]{0,60}$NAME\s+)(?!-)$VALUE""" to "$1***",
    """(?i)((?<![^\s"'])--?[a-z-]{0,20}pass(?:=|\s+))(?!-)$VALUE""" to "$1***",
    """(\b[A-Z_]{0,30}PASS=)$VALUE""" to "$1***",
    """((?<![^\s"'])(?:-u|--user)[ =]["']?[^\s:"']{1,60}:)[^\s"']+""" to "$1***",
    """(\bsshpass\s+-p\s*)$VALUE""" to "$1***",
    """(\blocksettings\s+[a-z-]{1,30}\s+--old\s+)$VALUE""" to "$1***",
    """(\blocksettings\s+set-(?:pin|password|pattern)\s+(?:--old\s+\*{3}\s+)?)(?!-)$VALUE""" to "$1***",
    // The extras of `am`, such as -e password X.
    """(?i)((?<![^\s"'])(?:-e|--es)\s+[\w.-]{0,60}$NAME[\w.-]{0,60}\s+)$VALUE""" to "$1***",
    """(\b(?:input\s+(?:-d\s+\d+\s+)?(?:[a-z]+\s+)?|ui\s+)text\s+)$TYPED""" to "$1***",
).map { (pattern, shown) -> Regex(pattern) to shown }
