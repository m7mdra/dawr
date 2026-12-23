package dawr.cli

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

/** What the one who asked can do after a no with this [message]. */
internal fun afterNo(message: String, ticket: HolderKey) = """
    holder declined: $message
    Ticket ${ticket.id} keeps its place for ${exactDuration(GRACE_SECS)}.
      keep waiting: dawr wait --ticket $ticket
      another device: dawr cancel $ticket, then pick one from `dawr list`
""".trimIndent()

/** How an agent asks a person for the device that it lost. */
internal fun TakenOver.toText(key: HolderKey) = "ask for it back: dawr claim --device $deviceId --wait --ask \"REASON\" --back $key"
