package app.nectar.ui.shared

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextAlign

@Composable
internal fun Waiting(text: String) {
    CircularProgressIndicator()
    Text(text, textAlign = TextAlign.Center)
}
