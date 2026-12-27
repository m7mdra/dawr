package dawr.app

import androidx.compose.ui.window.TrayState
import dawr.desk.News
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals

class NotificationsTest {
    @Test
    fun `news that comes at the same moment is all shown`() = runBlocking {
        val news = Channel<News>(Channel.UNLIMITED)
        listOf("one", "two", "three").forEach { news.trySend(News("$it is yours", "text")) }
        news.close()
        val tray = TrayState()
        val shown = mutableListOf<String>()
        val icon = launch { tray.notificationFlow.collect { shown += it.title } }
        yield()

        tray.announce(news)

        icon.cancel()
        assertEquals(listOf("one is yours", "two is yours", "three is yours"), shown)
    }
}
