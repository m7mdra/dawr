package dawr.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dawr.core.MAX_REQUEST_TEXT
import dawr.desk.Release
import dawr.desk.notice

@Composable
fun SmallButton(text: String, color: Color = colors.ink, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick,
        Modifier.height(28.dp),
        enabled,
        shape = RoundedCornerShape(6.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
        border = BorderStroke(1.dp, colors.line),
        contentPadding = PaddingValues(horizontal = 10.dp),
    ) { Text(text, style = Type.small) }
}

/** Shows for a few seconds why something did not work. */
@Composable
fun Messages(messages: SnackbarHostState, modifier: Modifier = Modifier) = SnackbarHost(messages, modifier) {
    Snackbar(Modifier.padding(12.dp)) { Text(it.visuals.message, style = Type.body, maxLines = 3, overflow = TextOverflow.Ellipsis) }
}

/** Asks for a text that an agent reads. It can stay empty when it is not [required]. */
@Composable
fun ReasonDialog(title: String, text: String, confirm: String, label: String, required: Boolean, onDismiss: () -> Unit, onConfirm: (String?) -> Unit) {
    var reason by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { SmallButton(confirm, colors.warning, enabled = !required || reason.isNotBlank()) { onConfirm(reason.trim().ifEmpty { null }) } },
        dismissButton = { SmallButton("Cancel", onClick = onDismiss) },
        title = { Text(title, style = Type.heading, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text, style = Type.body, maxLines = 6, overflow = TextOverflow.Ellipsis)
                OutlinedTextField(reason, { reason = it.take(MAX_REQUEST_TEXT) }, singleLine = true, textStyle = Type.body, label = { Text(label, style = Type.small) })
            }
        },
        shape = RoundedCornerShape(12.dp),
    )
}

@Composable
fun UpdateButton(release: Release, open: (String) -> Unit) = SmallButton(release.notice(), colors.person) { open(release.page) }
