package dawr.app

import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.TrayState
import dawr.desk.News
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay

suspend fun TrayState.announce(news: ReceiveChannel<News>) {
    for (item in news) {
        sendNotification(Notification(item.title, item.text))
        // The tray drops one that comes while it still shows the last one.
        delay(PAUSE_MS)
    }
}

private const val PAUSE_MS = 500L
