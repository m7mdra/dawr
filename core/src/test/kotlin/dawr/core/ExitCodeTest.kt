package dawr.core

import kotlin.test.Test
import kotlin.test.assertEquals

class ExitCodeTest {
    @Test
    fun `codes match the CLI spec`() {
        val expected = mapOf(
            ExitCode.SUCCESS to 0,
            ExitCode.GUARD_BLOCKED to 2,
            ExitCode.BUSY to 3,
            ExitCode.NO_MATCH to 4,
            ExitCode.WAIT_TIMED_OUT to 5,
            ExitCode.LEASE_LOST to 6,
            ExitCode.UNKNOWN_LEASE to 7,
            ExitCode.NOT_HOLDER to 8,
            ExitCode.MAX_EXCEEDED to 9,
            ExitCode.USAGE to 64,
        )
        assertEquals(expected, ExitCode.entries.associateWith { it.code })
    }
}
