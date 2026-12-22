package dawr.core

/** A rounded time for people to read. */
fun duration(seconds: Long): String = when {
    seconds < 60 -> "${seconds.coerceAtLeast(0)}s"
    seconds < 3600 -> "${seconds / 60}m"
    else -> "${seconds / 3600}h ${seconds % 3600 / 60}m"
}
