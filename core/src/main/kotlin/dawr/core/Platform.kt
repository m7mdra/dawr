package dawr.core

import java.time.Duration

/** Finds the devices of some [kinds]. A provider that cannot run on this machine is skipped. */
interface DeviceProvider {
    val name: String
    val kinds: Set<DeviceKind>
    fun isAvailable(): Boolean
    fun discover(): Discovery
}

/** A running command. The start time tells it apart from a later process with the same pid. */
data class ProcessRef(val pid: Long, val startedAt: Long)

interface ProcessControl {
    fun isAlive(process: ProcessRef): Boolean

    /** Asks the command and its children to stop, and kills what is left after [grace]. */
    fun stopTree(process: ProcessRef, grace: Duration)
}

interface LoginItem {
    fun isEnabled(): Boolean
    fun setEnabled(enabled: Boolean)
}
