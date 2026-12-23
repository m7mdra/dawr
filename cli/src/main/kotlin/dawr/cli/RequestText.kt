package dawr.cli

import dawr.core.Device
import dawr.core.DeviceState
import dawr.core.GRACE_SECS
import dawr.core.HolderKey
import dawr.core.Request
import dawr.core.TakenOver

/** What the holder reads. [lease] is its key, or what stands for it when only the holder knows it. */
internal fun Request.toText(deviceId: String, lease: String) = """
    $owner asks for $deviceId, which you hold with lease $leaseId. Its reason: "$reason"
    accept: dawr release $lease    (--now also stops a running command)
    decline: dawr decline $lease "MESSAGE"
    Without an answer you keep the device.
""".trimIndent()

/** What the one who asked reads. Null as long as nothing has happened. */
internal fun Request.answer(): String? = when {
    declined != null -> "holder declined: $declined"
    seen -> "holder has seen the request"
    else -> null
}

private const val SHOWN_DEVICES = 5

/** What the one who asked can do after a no with this [message]. An agent tends to take the first way, so waiting comes last. */
internal fun afterNo(message: String, ticket: HolderKey, free: List<Device>): String {
    val devices = free.take(SHOWN_DEVICES).map { device ->
        val details = listOfNotNull(device.name, device.os, device.state.id.takeIf { device.state == DeviceState.SHUTDOWN }).joinToString(", ")
        "  ${device.id}  $details".replace(Regex("\\p{Cntrl}+"), " ")
    }
    return listOfNotNull(
        "holder declined: $message",
        if (free.isEmpty()) "No other device that fits is free." else "These devices are free, and you can use any of them:",
        *devices.toTypedArray(),
        "  and ${free.size - SHOWN_DEVICES} more in `dawr list`".takeIf { free.size > SHOWN_DEVICES },
        "  take one: dawr cancel $ticket, then dawr claim --device ID".takeIf { free.isNotEmpty() },
        "Ticket ${ticket.id} keeps its place for ${exactDuration(GRACE_SECS)}.",
        "  keep waiting: dawr wait --ticket $ticket",
        "  leave the queue: dawr cancel $ticket".takeIf { free.isEmpty() },
    ).joinToString("\n")
}

/** How an agent asks a person for the device that it lost. */
internal fun TakenOver.toText(key: HolderKey) = "ask for it back: dawr claim --device $deviceId --wait --ask \"REASON\" --back $key"
