package dawr.app

import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.TrayState
import dawr.core.Device
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay

/** Tells the person about each device that a ticket of theirs has got. */
suspend fun TrayState.announce(grants: ReceiveChannel<Device>) {
    for (device in grants) {
        sendNotification(Notification("${device.name} is yours", "Release it in Dawr when you are done."))
        // The tray drops one that comes while it still shows the last one.
        delay(PAUSE_MS)
    }
}

private const val PAUSE_MS = 500L
