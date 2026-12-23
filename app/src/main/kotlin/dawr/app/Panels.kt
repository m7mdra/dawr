package dawr.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.awt.Cursor

/** What a person has set. A small window can show less of the panels. */
class PanelLayout {
    var shown by mutableStateOf(true)
    var height by mutableStateOf(230.dp)

    /** The part of the width that the queue gets. */
    var queueShare by mutableFloatStateOf(0.42f)
}

private val GAP = 12.dp
private val LEAST_DEVICES = 150.dp
private val LEAST_HEIGHT = 110.dp
private val LEAST_WIDTH = 220.dp

/** Puts the [devices] above the [queue] and the [events]. A person can drag the gaps between them. */
@Composable
fun Panels(layout: PanelLayout, modifier: Modifier, devices: @Composable () -> Unit, queue: @Composable () -> Unit, events: @Composable () -> Unit) =
    BoxWithConstraints(modifier) {
        val width = maxWidth - GAP
        fun fitHeight(wanted: Dp) = wanted.coerceAtMost(maxHeight - GAP - LEAST_DEVICES).coerceAtLeast(LEAST_HEIGHT)
        fun fitWidth(wanted: Dp) = wanted.coerceAtMost(width - LEAST_WIDTH).coerceAtLeast(LEAST_WIDTH)
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { devices() }
            if (!layout.shown) return@Column
            Handle("Change the height of the queue and the events", Orientation.Vertical) { layout.height = fitHeight(fitHeight(layout.height) - it) }
            Row(Modifier.height(fitHeight(layout.height))) {
                Box(Modifier.width(fitWidth(width * layout.queueShare))) { queue() }
                Handle("Change the width of the queue", Orientation.Horizontal) { layout.queueShare = fitWidth(fitWidth(width * layout.queueShare) + it) / width }
                Box(Modifier.weight(1f)) { events() }
            }
        }
    }

@Composable
private fun Handle(name: String, direction: Orientation, onDrag: (Dp) -> Unit) {
    val density = LocalDensity.current
    val upAndDown = direction == Orientation.Vertical
    val gap = if (upAndDown) Modifier.fillMaxWidth().height(GAP) else Modifier.fillMaxHeight().width(GAP)
    Box(
        gap.pointerHoverIcon(PointerIcon(Cursor(if (upAndDown) Cursor.N_RESIZE_CURSOR else Cursor.E_RESIZE_CURSOR)))
            .draggable(rememberDraggableState { onDrag(with(density) { it.toDp() }) }, direction)
            .semantics { contentDescription = name },
        Alignment.Center,
    ) {
        Box((if (upAndDown) Modifier.size(36.dp, 4.dp) else Modifier.size(4.dp, 36.dp)).background(colors.muted.copy(alpha = 0.45f), CircleShape))
    }
}
