package dawr.cli

import dawr.core.ClaimResult
import dawr.core.Device
import dawr.core.DeviceState
import dawr.core.Lease
import dawr.core.duration

/** Only `claim` and `wait` print the secret of a [lease]. The quotes are for zsh, which takes a bare `{device} >` as the name of a file handle. */
internal fun useLine(lease: String, device: Device) =
    "dawr exec $lease -- <command>" + if (device.state == DeviceState.ONLINE) "    (\"{device}\" expands to ${device.nativeId})" else ""

/** An agent without a label has the name of the user, so people are marked. */
internal fun who(owner: String, kind: String, note: String? = null): String {
    val notes = listOfNotNull("person".takeIf { kind == "human" }, note)
    return if (notes.isEmpty()) owner else "$owner (${notes.joinToString(", ")})"
}

internal fun Lease.endForPeople(now: Long) = expiresAt?.let { "${duration(it - now)} left" } ?: "until released"

/** What an agent reads when it gets a device. */
internal fun ClaimResult.Granted.toText(): String {
    val shutDown = device.state == DeviceState.SHUTDOWN
    val details = listOfNotNull(device.nativeId, device.os, device.state.id.takeIf { shutDown }).joinToString(", ")
    return listOfNotNull(
        "lease: $key",
        "device: ${device.id} ($details)",
        "idle timeout: ${exactDuration(idleSecs)}",
        "boot: dawr boot $key".takeIf { shutDown },
        "use: ${useLine("$key", device)}",
        "requests: dawr requests $key --wait    (as a background command, to hear when somebody else needs the device)",
        "release: dawr release $key",
    ).joinToString("\n")
}
