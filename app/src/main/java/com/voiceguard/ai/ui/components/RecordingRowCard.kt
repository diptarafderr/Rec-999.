package com.voiceguard.ai.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceguard.ai.audio.ActiveEngine
import com.voiceguard.ai.data.RecordingItem
import com.voiceguard.ai.engine.PlaybackState
import com.voiceguard.ai.engine.PlaybackTrackSource
import com.voiceguard.ai.ui.theme.DspAmber
import com.voiceguard.ai.ui.theme.ElectricCyan
import com.voiceguard.ai.ui.theme.NeuralEmerald
import com.voiceguard.ai.ui.theme.RecordCrimson
import com.voiceguard.ai.ui.theme.StudioCard
import com.voiceguard.ai.ui.theme.StudioCardBorder
import com.voiceguard.ai.ui.theme.StudioObsidian
import com.voiceguard.ai.ui.theme.TextPrimary
import com.voiceguard.ai.ui.theme.TextSecondary

@Composable
fun RecordingRowCard(
    item: RecordingItem,
    playback: PlaybackState,
    isTranscribing: Boolean,
    onTogglePlay: () -> Unit,
    onSwitchSource: (PlaybackTrackSource) -> Unit,
    onSeek: (Float) -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    onShare: (cleaned: Boolean) -> Unit,
    onTranscribe: () -> Unit
) {
    val isCurrent = playback.recordingId == item.id
    val isPlaying = isCurrent && playback.isPlaying
    val activeSource = if (isCurrent) playback.source else PlaybackTrackSource.CLEANED
    val clipboard = LocalClipboardManager.current

    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showShareDialog by remember { mutableStateOf(false) }

    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = StudioCard,
        border = BorderStroke(
            width = 1.dp,
            color = if (isPlaying) ElectricCyan.copy(alpha = 0.55f) else StudioCardBorder
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                FilledIconButton(
                    onClick = onTogglePlay,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (isPlaying) ElectricCyan else StudioObsidian,
                        contentColor = if (isPlaying) StudioObsidian else ElectricCyan
                    ),
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play"
                    )
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = item.title,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        IconButton(
                            onClick = { showRenameDialog = true },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = "Rename",
                                tint = TextSecondary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }

                    val engineTag = when (item.engineUsed) {
                        ActiveEngine.NEURAL_DTLN -> "DTLN AI"
                        ActiveEngine.DSP_WIENER -> "DSP Wiener"
                        ActiveEngine.RAW_BYPASS -> "Raw"
                    }
                    val engineColor = when (item.engineUsed) {
                        ActiveEngine.NEURAL_DTLN -> NeuralEmerald
                        ActiveEngine.DSP_WIENER -> DspAmber
                        ActiveEngine.RAW_BYPASS -> TextSecondary
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${formatDuration(item.durationMs)} • ${formatSize(item.sizeBytes)}",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                        Text(
                            text = "• $engineTag",
                            color = engineColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            if (isCurrent) {
                Spacer(Modifier.height(8.dp))
                val dur = playback.durationMs.coerceAtLeast(1L)
                val liveFraction = (playback.positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                val sliderValue = if (isScrubbing) scrubFraction else liveFraction
                val shownPosMs = if (isScrubbing) (scrubFraction * dur).toLong() else playback.positionMs

                Slider(
                    value = sliderValue,
                    onValueChange = {
                        isScrubbing = true
                        scrubFraction = it
                    },
                    onValueChangeFinished = {
                        onSeek(scrubFraction)
                        isScrubbing = false
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = ElectricCyan,
                        activeTrackColor = ElectricCyan,
                        inactiveTrackColor = StudioObsidian
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${formatDuration(shownPosMs)} / ${formatDuration(playback.durationMs)}",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = activeSource == PlaybackTrackSource.CLEANED,
                            onClick = { onSwitchSource(PlaybackTrackSource.CLEANED) },
                            label = { Text("Cleaned", fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = NeuralEmerald.copy(alpha = 0.2f),
                                selectedLabelColor = NeuralEmerald
                            )
                        )
                        FilterChip(
                            selected = activeSource == PlaybackTrackSource.ORIGINAL,
                            onClick = { onSwitchSource(PlaybackTrackSource.ORIGINAL) },
                            label = { Text("Original", fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = DspAmber.copy(alpha = 0.2f),
                                selectedLabelColor = DspAmber
                            )
                        )
                    }
                }
            }

            if (!item.transcript.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StudioObsidian,
                    border = BorderStroke(1.dp, StudioCardBorder)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = item.transcript,
                            color = TextPrimary,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { clipboard.setText(AnnotatedString(item.transcript)) },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy transcript",
                                tint = ElectricCyan,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onTranscribe,
                    enabled = !isTranscribing
                ) {
                    if (isTranscribing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = ElectricCyan
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Transcribing…", color = ElectricCyan, fontSize = 12.sp)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = ElectricCyan,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (item.transcript == null) "Transcribe (AI)" else "Re-transcribe",
                            color = ElectricCyan,
                            fontSize = 12.sp
                        )
                    }
                }

                Row {
                    IconButton(onClick = { showShareDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "Share WAV",
                            tint = TextSecondary
                        )
                    }
                    IconButton(onClick = { showDeleteDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete",
                            tint = RecordCrimson.copy(alpha = 0.85f)
                        )
                    }
                }
            }
        }
    }

    if (showRenameDialog) {
        var draft by remember(item.title) { mutableStateOf(item.title) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = StudioCard,
            title = { Text("Rename Recording", color = TextPrimary) },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    label = { Text("Title") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onRename(draft)
                    showRenameDialog = false
                }) { Text("Save", color = ElectricCyan) }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showShareDialog) {
        AlertDialog(
            onDismissRequest = { showShareDialog = false },
            containerColor = StudioCard,
            title = { Text("Export WAV Track", color = TextPrimary) },
            text = {
                Text(
                    "Choose whether to export the AI noise-cancelled WAV or the original raw microphone capture.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showShareDialog = false
                    onShare(true)
                }) { Text("Cleaned WAV", color = NeuralEmerald) }
            },
            dismissButton = {
                TextButton(onClick = {
                    showShareDialog = false
                    onShare(false)
                }) { Text("Original WAV", color = DspAmber) }
            }
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = StudioCard,
            title = { Text("Delete Recording?", color = TextPrimary) },
            text = {
                Text(
                    "Both Cleaned and Original WAV files for \"${item.title}\" will be deleted permanently.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    onDelete()
                }) { Text("Delete", color = RecordCrimson) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text("Cancel") }
            }
        )
    }
}

private fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%02d:%02d".format(min, sec)
}

private fun formatSize(bytes: Long): String =
    if (bytes >= 1024L * 1024L) {
        "%.1f MB".format(bytes / (1024f * 1024f))
    } else {
        "${(bytes / 1024L).coerceAtLeast(1L)} KB"
    }
