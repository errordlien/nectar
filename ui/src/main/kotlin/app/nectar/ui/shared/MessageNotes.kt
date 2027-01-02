package app.nectar.ui.shared

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
internal fun NotPassedOn(modifier: Modifier = Modifier) {
    Text(
        "This network may not show your reaction to the other person.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

internal fun repliesLabel(count: Int) = if (count == 1) "1 reply" else "$count replies"
