package dawr.cli

private val pattern = Regex("(\\d+)([smh])")

/** Seconds of a text such as `90s`, `30m` or `2h`, or null when it is not one. */
internal fun parseDuration(text: String): Long? {
    val (count, unit) = pattern.matchEntire(text)?.destructured ?: return null
    val seconds = mapOf("s" to 1L, "m" to 60L, "h" to 3600L).getValue(unit)
    return count.toLongOrNull()?.takeIf { it in 1..Int.MAX_VALUE / seconds }?.times(seconds)
}

/** The same form that [parseDuration] reads. */
internal fun exactDuration(seconds: Long): String = when {
    seconds % 3600 == 0L -> "${seconds / 3600}h"
    seconds % 60 == 0L -> "${seconds / 60}m"
    else -> "${seconds}s"
}

/** A rounded time for people to read. */
internal fun duration(seconds: Long): String = when {
    seconds < 60 -> "${seconds.coerceAtLeast(0)}s"
    seconds < 3600 -> "${seconds / 60}m"
    else -> "${seconds / 3600}h ${seconds % 3600 / 60}m"
}
