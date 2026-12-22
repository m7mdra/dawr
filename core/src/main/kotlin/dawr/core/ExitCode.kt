package dawr.core

/** Exit codes of the `dawr` CLI. */
enum class ExitCode(val code: Int) {
    SUCCESS(0),
    GUARD_BLOCKED(2),
    BUSY(3),
    NO_MATCH(4),
    WAIT_TIMED_OUT(5),
    LEASE_LOST(6),
    UNKNOWN_LEASE(7),
    NOT_HOLDER(8),
    MAX_EXCEEDED(9),
    USAGE(64),
}
