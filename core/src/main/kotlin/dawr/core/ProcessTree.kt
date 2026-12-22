package dawr.core

/**
 * The processes of a command that has no session of its own. A child whose parent has exited is no longer linked to the
 * command, so every look keeps the ones that it saw. Those that do not [belong] to it any more are left out.
 */
internal class ProcessTree(root: ProcessRef, private val belong: (pid: Long) -> Boolean = { true }) {
    private var seen = listOf(root)

    @Synchronized
    fun alive(): List<ProcessRef> {
        val known = seen.mapNotNull(::handleOf)
        seen = (known + known.flatMap { it.descendants().toList() }).distinctBy { it.pid() }.filter { belong(it.pid()) }.map { refOf(it.pid()) }
        return seen
    }
}
