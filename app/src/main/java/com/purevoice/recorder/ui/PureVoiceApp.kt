package com.purevoice.recorder.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.UsbOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.purevoice.recorder.audio.RecorderMode
import com.purevoice.recorder.audio.UiState
import com.purevoice.recorder.data.RecordingItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PureVoiceApp(
    state: UiState,
    hasRecordPermission: Boolean,
    onRequestPermission: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onStartEnrollment: () -> Unit,
    onCancelEnrollment: () -> Unit,
    onDeleteVoiceprint: () -> Unit,
    onNoiseSuppressionChanged: (Boolean) -> Unit,
    onSpeakerLockChanged: (Boolean) -> Unit,
    onThresholdChanged: (Float) -> Unit,
    onAllowBuiltinMicChanged: (Boolean) -> Unit,
    onPlayRecording: (RecordingItem) -> Unit,
    onDeleteRecording: (RecordingItem) -> Unit,
    onShareRecording: (RecordingItem) -> Unit,
    onRefreshRecordings: () -> Unit,
    onClearStatus: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var showEnrollmentDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteVoiceprintDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.errorMessage) {
        val msg = state.errorMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            onClearStatus()
        }
    }
    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            onClearStatus()
        }
    }

    // Auto-close enrollment dialog when enrollment finishes.
    LaunchedEffect(state.isEnrolling) {
        if (!state.isEnrolling && showEnrollmentDialog && state.mode != RecorderMode.ENROLLING) {
            // Keep dialog open only if still enrolling; close when done.
            showEnrollmentDialog = false
        }
    }

    if (showEnrollmentDialog) {
        EnrollmentDialog(
            isEnrolling = state.isEnrolling,
            progress = state.enrollmentProgress,
            status = state.enrollmentStatus,
            onStart = {
                if (!hasRecordPermission) onRequestPermission() else onStartEnrollment()
            },
            onCancel = {
                if (state.isEnrolling) onCancelEnrollment()
                showEnrollmentDialog = false
            },
            onDismiss = {
                if (!state.isEnrolling) showEnrollmentDialog = false
            }
        )
    }

    if (showDeleteVoiceprintDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteVoiceprintDialog = false },
            title = { Text("Delete voiceprint?") },
            text = { Text("Speaker Lock will be disabled until you enroll your voice again.") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteVoiceprintDialog = false
                    onDeleteVoiceprint()
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteVoiceprintDialog = false }) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("PureVoice Recorder", fontWeight = FontWeight.SemiBold)
                        Text(
                            "USB-only clean voice capture",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                UsbStatusCard(
                    usbConnected = state.usbConnected,
                    usbMicName = state.usbMicName,
                    allowBuiltinMicForTesting = state.allowBuiltinMicForTesting,
                    onAllowBuiltinMicChanged = onAllowBuiltinMicChanged,
                    isBusy = state.mode != RecorderMode.IDLE
                )
            }

            item {
                VoiceProfileCard(
                    isModelAvailable = state.isModelAvailable,
                    isEnrolled = state.isVoiceprintEnrolled,
                    isBusy = state.mode != RecorderMode.IDLE,
                    onEnrollClick = { showEnrollmentDialog = true },
                    onDeleteClick = { showDeleteVoiceprintDialog = true }
                )
            }

            item {
                RecorderConsoleCard(
                    state = state,
                    hasRecordPermission = hasRecordPermission,
                    onRequestPermission = onRequestPermission,
                    onStartRecording = onStartRecording,
                    onStopRecording = onStopRecording,
                    onNoiseSuppressionChanged = onNoiseSuppressionChanged,
                    onSpeakerLockChanged = onSpeakerLockChanged,
                    onThresholdChanged = onThresholdChanged
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Saved recordings",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onRefreshRecordings) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh recordings")
                    }
                }
            }

            if (state.recordings.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Text(
                            text = "No recordings yet. Connect a USB mic and tap Record.",
                            modifier = Modifier.padding(16.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(state.recordings, key = { it.file.absolutePath }) { item ->
                    RecordingRow(
                        item = item,
                        isPlaying = state.isPlaying && state.currentlyPlayingPath == item.file.absolutePath,
                        onPlay = { onPlayRecording(item) },
                        onShare = { onShareRecording(item) },
                        onDelete = { onDeleteRecording(item) }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun UsbStatusCard(
    usbConnected: Boolean,
    usbMicName: String?,
    allowBuiltinMicForTesting: Boolean,
    onAllowBuiltinMicChanged: (Boolean) -> Unit,
    isBusy: Boolean
) {
    val bg = if (usbConnected) Color(0xFF163B2A) else Color(0xFF3A1D1D)
    val fg = if (usbConnected) Color(0xFF8BE0B3) else Color(0xFFFFB4AB)
    val icon = if (usbConnected) Icons.Default.Usb else Icons.Default.UsbOff

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(bg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = fg)
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (usbConnected) "USB microphone connected" else "USB microphone not connected",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (usbConnected) (usbMicName ?: "USB Microphone")
                        else "Plug in an external USB mic to record",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (usbConnected) fg else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                StatusBadge(connected = usbConnected)
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Allow built-in mic (testing)", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "For development only. Production use requires USB mic.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = allowBuiltinMicForTesting,
                    onCheckedChange = onAllowBuiltinMicChanged,
                    enabled = !isBusy
                )
            }
        }
    }
}

@Composable
private fun StatusBadge(connected: Boolean) {
    val bg = if (connected) Color(0xFF1E7A4A) else Color(0xFF8C2F2F)
    val text = if (connected) "READY" else "NO USB"
    Surface(color = bg, shape = RoundedCornerShape(999.dp)) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun VoiceProfileCard(
    isModelAvailable: Boolean,
    isEnrolled: Boolean,
    isBusy: Boolean,
    onEnrollClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Mic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    "Voice profile",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = when {
                    !isModelAvailable -> "Speaker model missing. Add speaker_embedding.onnx to assets to enable Speaker Lock."
                    isEnrolled -> "Your voiceprint is enrolled. Speaker Lock can isolate your voice."
                    else -> "No voiceprint enrolled. Record a 7-second sample to enable Speaker Lock."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!isModelAvailable) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = Color(0xFFFFCC80),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        "RNNoise works without the model. Speaker Lock needs the ONNX model.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onEnrollClick,
                    enabled = !isBusy
                ) {
                    Text(if (isEnrolled) "Re-enroll voice" else "Enroll voice (7s)")
                }
                if (isEnrolled) {
                    OutlinedButton(onClick = onDeleteClick, enabled = !isBusy) {
                        Text("Delete")
                    }
                }
            }
        }
    }
}

@Composable
private fun RecorderConsoleCard(
    state: UiState,
    hasRecordPermission: Boolean,
    onRequestPermission: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onNoiseSuppressionChanged: (Boolean) -> Unit,
    onSpeakerLockChanged: (Boolean) -> Unit,
    onThresholdChanged: (Float) -> Unit
) {
    val level by animateFloatAsState(targetValue = state.currentLevel.coerceIn(0f, 1f), label = "level")
    val gain by animateFloatAsState(targetValue = state.currentGain.coerceIn(0f, 1f), label = "gain")
    val canRecord = state.usbConnected || state.allowBuiltinMicForTesting

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Recorder console",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = formatElapsed(state.elapsedMs),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (state.isRecording) Color(0xFFFF8A80) else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            LevelMeter(level = level, gain = gain, active = state.isRecording || state.isEnrolling)
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    "Input level",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Gate: ${(gain * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            SettingSwitchRow(
                title = "AI Noise Cancellation (RNNoise)",
                subtitle = "Removes steady background noise in real time",
                checked = state.noiseSuppressionEnabled,
                enabled = state.mode != RecorderMode.ENROLLING,
                onCheckedChange = onNoiseSuppressionChanged
            )
            Spacer(modifier = Modifier.height(8.dp))
            SettingSwitchRow(
                title = "Only My Voice (Speaker Lock)",
                subtitle = if (state.isVoiceprintEnrolled)
                    "Attenuates other speakers using your enrolled voiceprint"
                else
                    "Enroll your voice first to enable this",
                checked = state.speakerLockEnabled,
                enabled = state.mode != RecorderMode.ENROLLING && state.isVoiceprintEnrolled,
                onCheckedChange = onSpeakerLockChanged
            )

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                "Speaker match threshold: ${"%.2f".format(state.similarityThreshold)}",
                style = MaterialTheme.typography.bodyMedium
            )
            Slider(
                value = state.similarityThreshold,
                onValueChange = onThresholdChanged,
                valueRange = 0.40f..0.95f,
                enabled = state.isVoiceprintEnrolled && state.mode != RecorderMode.ENROLLING
            )
            Text(
                text = "Live similarity: ${"%.2f".format(state.currentSimilarity)}" +
                        if (state.speakerLockEnabled) "  •  ${if (state.currentSimilarity >= state.similarityThreshold) "MATCH" else "GATED"}" else "",
                style = MaterialTheme.typography.labelMedium,
                color = if (state.speakerLockEnabled && state.currentSimilarity >= state.similarityThreshold)
                    Color(0xFF8BE0B3) else MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val recordButtonEnabled = state.mode != RecorderMode.ENROLLING
                Button(
                    onClick = {
                        when {
                            !hasRecordPermission -> onRequestPermission()
                            state.isRecording -> onStopRecording()
                            canRecord -> onStartRecording()
                            else -> onStartRecording() // will show error from VM
                        }
                    },
                    enabled = recordButtonEnabled,
                    modifier = Modifier
                        .weight(1f)
                        .height(56.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.isRecording) Color(0xFFB23A3A) else MaterialTheme.colorScheme.primary
                    ),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(
                        if (state.isRecording) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = null
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (state.isRecording) "Stop" else "Record", fontWeight = FontWeight.SemiBold)
                }

                FilledTonalButton(
                    onClick = { if (!hasRecordPermission) onRequestPermission() else if (state.isRecording) onStopRecording() else onStartRecording() },
                    enabled = false,
                    modifier = Modifier.height(56.dp),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text("WAV")
                }
            }

            if (!canRecord) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    "Recording is disabled until a USB microphone is connected.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (!hasRecordPermission) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "Microphone permission is required.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun LevelMeter(level: Float, gain: Float, active: Boolean) {
    val bars = 28
    val activeBars = (level * bars).toInt().coerceIn(0, bars)
    val gateColor = if (gain > 0.6f) Color(0xFF56D38A) else if (gain > 0.2f) Color(0xFFFFCC66) else Color(0xFFFF7A7A)
    val idleColor = MaterialTheme.colorScheme.surfaceVariant

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF0F1715))
            .padding(horizontal = 10.dp, vertical = 10.dp)
    ) {
        val gap = 6f
        val barWidth = (size.width - gap * (bars - 1)) / bars
        val radius = CornerRadius(6f, 6f)
        for (i in 0 until bars) {
            val x = i * (barWidth + gap)
            val barHeightRatio = 0.25f + (i.toFloat() / bars.toFloat()) * 0.75f
            val h = size.height * barHeightRatio
            val y = size.height - h
            val color = when {
                i < activeBars && i < bars * 0.6f -> Color(0xFF56D38A)
                i < activeBars && i < bars * 0.82f -> Color(0xFFFFCC66)
                i < activeBars -> Color(0xFFFF7A7A)
                else -> idleColor.copy(alpha = 0.35f)
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(x, y),
                size = Size(barWidth, h),
                cornerRadius = radius
            )
        }

        // Gate indicator line
        val gateX = size.width * gain.coerceIn(0f, 1f)
        drawLine(
            color = gateColor.copy(alpha = if (active) 0.9f else 0.4f),
            start = Offset(gateX, 0f),
            end = Offset(gateX, size.height),
            strokeWidth = 3f
        )
    }
}

@Composable
private fun RecordingRow(
    item: RecordingItem,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(onClick = onPlay, shape = CircleShape, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(44.dp)) {
                Icon(
                    if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play"
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    "${formatDuration(item.durationMs)}  •  ${formatBytes(item.sizeBytes)}  •  ${formatDate(item.lastModifiedMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onShare) {
                Icon(Icons.Default.Share, contentDescription = "Share")
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Delete")
            }
        }
    }
}

@Composable
private fun EnrollmentDialog(
    isEnrolling: Boolean,
    progress: Float,
    status: String,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Enroll your voice") },
        text = {
            Column {
                Text(
                    "Use your USB microphone and read this prompt at a natural pace for 7 seconds:\n\n" +
                            "\"This is my voice. PureVoice Recorder will learn my voiceprint so it can keep my speech and reduce other sounds.\""
                )
                Spacer(modifier = Modifier.height(16.dp))
                if (isEnrolling || progress > 0f) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        status.ifBlank { "Recording..." },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        "Tip: keep the mic at your normal speaking distance and avoid other speakers during enrollment.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            if (!isEnrolling) {
                Button(onClick = onStart) { Text("Start 7s enrollment") }
            } else {
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        },
        dismissButton = {
            if (!isEnrolling) {
                TextButton(onClick = onCancel) { Text("Close") }
            }
        }
    )
}

private fun formatElapsed(ms: Long): String {
    val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(ms)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    val tenths = (ms % 1000) / 100
    return "%02d:%02d.%01d".format(minutes, seconds, tenths)
}

private fun formatDuration(ms: Long): String {
    if (ms <= 0) return "00:00"
    val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(ms)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%02d:%02d".format(minutes, seconds)
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    return "%.1f MB".format(mb)
}

private fun formatDate(epochMs: Long): String {
    if (epochMs <= 0) return ""
    val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMs))
}
