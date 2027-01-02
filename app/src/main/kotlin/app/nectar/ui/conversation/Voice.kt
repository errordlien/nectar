package app.nectar.ui.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.ui.shared.FLAT_WAVEFORM
import app.nectar.ui.shared.Waveform
import app.nectar.ui.shared.formatDuration
import app.nectar.voice.VoicePlayback
import app.nectar.voice.VoiceRecorder

/** A voice message bubble: play/pause, waveform (tap to seek), time. */
@Composable
internal fun VoiceContent(
    body: MessageBody.Voice,
    playback: VoicePlayback?,
    textColor: Color,
    onToggle: () -> Unit,
    onSeek: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.width(240.dp)) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (playback?.isLoading == true) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                FilledIconButton(onClick = onToggle, modifier = Modifier.size(40.dp)) {
                    Icon(
                        if (playback?.isPlaying == true) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (playback?.isPlaying == true) "Pause" else "Play voice message",
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Waveform(
            levels = body.waveform.ifEmpty { FLAT_WAVEFORM },
            progress = playback?.progress ?: 0f,
            played = MaterialTheme.colorScheme.primary,
            unplayed = textColor.copy(alpha = 0.35f),
            modifier = Modifier
                .weight(1f)
                .height(32.dp)
                .pointerInput(body.media) {
                    detectTapGestures { offset -> onSeek((offset.x / size.width).coerceIn(0f, 1f)) }
                },
        )
        Spacer(Modifier.width(8.dp))
        val shown = when {
            playback != null && playback.positionMillis > 0 -> playback.positionMillis
            else -> body.durationMillis ?: playback?.durationMillis ?: 0
        }
        Text(formatDuration(shown), style = MaterialTheme.typography.labelMedium, color = textColor.copy(alpha = 0.8f))
    }
}

/** Replaces the composer while recording: discard, live meter + timer, send. */
@Composable
internal fun RecordingBar(recorder: VoiceRecorder, onCancel: () -> Unit, onSend: () -> Unit) {
    val elapsed by recorder.elapsedMillis.collectAsStateWithLifecycle()
    val levels by recorder.levels.collectAsStateWithLifecycle()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(onClick = onCancel) { Icon(Icons.Outlined.Delete, "Discard recording", tint = MaterialTheme.colorScheme.error) }
        Box(Modifier.size(10.dp).background(Color(0xFFE53935), CircleShape))
        Text(formatDuration(elapsed), style = MaterialTheme.typography.titleSmall)
        Waveform(
            // Pad on the left so the meter scrolls in from the right.
            levels = List((VoiceRecorder.METER_POINTS - levels.size).coerceAtLeast(0)) { 0.02f } + levels,
            progress = 1f,
            played = MaterialTheme.colorScheme.primary,
            unplayed = MaterialTheme.colorScheme.outline,
            modifier = Modifier.weight(1f).height(32.dp),
        )
        FilledIconButton(onClick = onSend, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.Send, "Send voice message")
        }
    }
}
