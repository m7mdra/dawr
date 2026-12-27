package dawr.tui

import java.text.BreakIterator

/** What a reader sees as one character. The terminal needs [width] cells for it. */
internal data class Cluster(val text: String, val width: Int)

private const val JOINER = 0x200D
private const val EMOJI_FORM = 0xFE0F

/**
 * Splits [text] for the terminal. Names and reasons come from agents, so nothing here can move the cursor, change a
 * color or turn the reading direction.
 */
internal fun clusters(text: String): List<Cluster> {
    val clean = StringBuilder()
    text.codePoints().forEach { char ->
        when (Character.getType(char).toByte()) {
            Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SPACE_SEPARATOR -> clean.append(' ')
            Character.FORMAT -> if (char == JOINER) clean.appendCodePoint(char)
            Character.SURROGATE -> Unit
            else -> clean.appendCodePoint(char)
        }
    }
    val borders = BreakIterator.getCharacterInstance().apply { setText("$clean") }
    return generateSequence(borders.first() to borders.next()) { (_, end) -> end to borders.next() }
        .takeWhile { (_, end) -> end != BreakIterator.DONE }
        .map { (start, end) -> clean.substring(start, end) }
        .map { Cluster(it, widthOf(it)) }
        .filter { it.width > 0 }
        .toList()
}

private fun widthOf(cluster: String): Int {
    val first = cluster.codePointAt(0)
    return when {
        Character.getType(first).toByte() in marks || first == JOINER -> 0
        isWide(first) || cluster.codePoints().anyMatch { it == EMOJI_FORM } -> 2
        else -> 1
    }
}

private val marks = setOf(Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK)

private val wide = listOf(
    0x1100..0x115F, 0x2E80..0x303E, 0x3041..0x33FF, 0x3400..0x4DBF, 0x4E00..0x9FFF, 0xA000..0xA4CF, 0xA960..0xA97C,
    0xAC00..0xD7A3, 0xF900..0xFAFF, 0xFE30..0xFE6F, 0xFF00..0xFF60, 0xFFE0..0xFFE6, 0x20000..0x3FFFD,
)

private fun isWide(char: Int) = Character.isEmojiPresentation(char) || wide.any { char in it }

/** The [text] without what could control the terminal. */
internal fun cleaned(text: String) = clusters(text).joinToString("") { it.text }

internal fun widthOfText(text: String) = clusters(text).sumOf { it.width }

/** The lines of [text] when each has room for [width] cells. The last of [maxLines] ends with dots when there is more. */
internal fun wrap(text: String, width: Int, maxLines: Int = Int.MAX_VALUE): List<String> {
    val lines = mutableListOf<String>()
    var line = StringBuilder()
    var used = 0
    fun next() {
        lines += "$line".trimEnd()
        line = StringBuilder()
        used = 0
    }
    for (word in words(text)) {
        val length = word.sumOf { it.width }
        val blank = word.all { it.text == " " }
        if (used + length > width && !blank && length <= width) next()
        for (cluster in word) {
            if (used + cluster.width > width) if (blank) break else next()
            if (blank && used == 0) continue
            line.append(cluster.text)
            used += cluster.width
        }
    }
    if (line.isNotBlank()) next()
    return if (lines.size <= maxLines) lines else lines.take(maxLines - 1) + shorten(lines.drop(maxLines - 1).take(2).joinToString(" "), width, always = true)
}

/** Words and the blanks between them. */
private fun words(text: String): List<List<Cluster>> {
    val words = mutableListOf<MutableList<Cluster>>()
    for (cluster in clusters(text)) {
        val last = words.lastOrNull()
        if (last != null && (last.last().text == " ") == (cluster.text == " ")) last += cluster else words += mutableListOf(cluster)
    }
    return words
}

/** Ends with dots when [text] needs more than [width] cells, or [always]. */
internal fun shorten(text: String, width: Int, always: Boolean = false): String {
    val all = clusters(text)
    if (!always && all.sumOf { it.width } <= width) return all.joinToString("") { it.text }
    var used = 0
    return all.takeWhile { used += it.width; used < width }.joinToString("") { it.text }.trimEnd() + if (width > 0) "\u2026" else ""
}

/** The end of [text] that fits into [width] cells. A person who types sees what they typed last. */
internal fun endOf(text: String, width: Int): String {
    var used = 0
    return clusters(text).takeLastWhile { used += it.width; used <= width }.joinToString("") { it.text }
}
