package app.nectar.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType

/**
 * Keyboard for free text people write to each other (messages, captions, polls).
 * Compose text fields default to no capitalisation, so the keyboard must be asked
 * for sentence caps explicitly, like a TextView with `textCapSentences`.
 */
val MessageKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.Sentences,
    keyboardType = KeyboardType.Text,
    autoCorrectEnabled = true,
)
