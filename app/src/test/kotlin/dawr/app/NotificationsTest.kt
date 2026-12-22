package dawr.app

import androidx.compose.ui.window.TrayState
import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals

class NotificationsTest {
    @Test
    fun `each device that comes at the same moment gets its notification`() = runBlocking {
        val grants = Channel<Device>(Channel.UNLIMITED)
        listOf("one", "two", "three").forEach { grants.trySend(Device("android:$it", DeviceKind.ANDROID_REAL, it, it, null, DeviceState.ONLINE)) }
        grants.close()
        val tray = TrayState()
        val shown = mutableListOf<String>()
        val icon = launch { tray.notificationFlow.collect { shown += it.title } }
        yield()

        tray.announce(grants)

        icon.cancel()
        assertEquals(listOf("one is yours", "two is yours", "three is yours"), shown)
    }
}
