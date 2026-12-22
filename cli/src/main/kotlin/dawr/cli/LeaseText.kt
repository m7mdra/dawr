package dawr.cli

import dawr.core.ClaimResult
import dawr.core.DeviceState

/** What an agent reads when it gets a device. */
internal fun ClaimResult.Granted.toText(): String {
    val details = listOfNotNull(device.nativeId, device.os, device.state.id.takeIf { device.state == DeviceState.SHUTDOWN }).joinToString(", ")
    val address = if (device.state == DeviceState.ONLINE) "    ({device} expands to ${device.nativeId})" else ""
    return """
        lease: $key
        device: ${device.id} ($details)
        idle timeout: ${exactDuration(idleSecs)}
        use: dawr exec $key -- <command>$address
        release: dawr release $key
    """.trimIndent()
}
