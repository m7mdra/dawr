package dawr.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dawr.core.Board
import dawr.core.Card
import dawr.core.Device
import dawr.core.DeviceKind
import dawr.core.DeviceState
import dawr.desk.DeskState
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HEIGHT = "Change the height of the queue and the events"
private const val WIDTH = "Change the width of the queue"

@OptIn(ExperimentalTestApi::class)
class PanelsTest {
    private var size by mutableStateOf(DpSize(1000.dp, 750.dp))

    private fun screen(block: ComposeUiTest.() -> Unit) = runComposeUiTest {
        val phone = Device("android:Pixel", DeviceKind.ANDROID_REAL, "Pixel", "Pixel", "Android 14", DeviceState.ONLINE)
        val state = DeskState(Board(listOf(Card(phone, null, null, null)), emptyList(), emptyList()), 100_000)
        setContent { DeskTheme(inDark = false) { Box(Modifier.requiredSize(size)) { DeskScreen(state, {}) } } }
        block()
    }

    private fun ComposeUiTest.drag(name: String, x: Int = 0, y: Int = 0) = onNodeWithContentDescription(name).performMouseInput {
        moveTo(center)
        press()
        repeat(10) { moveBy(Offset(x / 10f, y / 10f)) }
        release()
    }

    private fun ComposeUiTest.bounds(text: String) = onNodeWithText(text).getUnclippedBoundsInRoot()

    private fun ComposeUiTest.assertAllVisible() = listOf("Claim", "Queue", "Nobody waits for a device.", "Events", "Nothing has happened yet.").forEach { onNodeWithText(it).assertIsDisplayed() }

    @Test
    fun `the queue and the events can be hidden and shown again`() = screen {
        onNodeWithText("Hide queue and events").performClick()

        listOf("Queue", "Events").forEach { onNodeWithText(it).assertDoesNotExist() }
        onNodeWithText("Claim").assertIsDisplayed()

        onNodeWithText("Show queue and events").performClick()
        assertAllVisible()
    }

    @Test
    fun `the gaps can be dragged`() = screen {
        val (queue, events) = bounds("Queue") to bounds("Events")

        drag(HEIGHT, y = -100)
        drag(WIDTH, x = 60)

        assertEquals(-100f, (bounds("Queue").top - queue.top).value, 2f)
        assertEquals(60f, (bounds("Events").left - events.left).value, 2f)
    }

    @Test
    fun `the devices and each panel stay visible`() = screen {
        listOf(-2_000, 2_000).forEach { far ->
            drag(HEIGHT, y = far)
            assertAllVisible()
            drag(WIDTH, x = far)
            assertAllVisible()
        }
    }

    @Test
    fun `a smaller window takes from the panels first, and a larger one gives it back`() = screen {
        drag(HEIGHT, y = -2_000)
        val large = bounds("Queue").top

        size = DpSize(640.dp, 530.dp)
        assertAllVisible()

        size = DpSize(1000.dp, 750.dp)
        assertEquals(large, bounds("Queue").top)
    }
}
