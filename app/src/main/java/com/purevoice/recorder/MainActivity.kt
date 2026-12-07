package com.purevoice.recorder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.purevoice.recorder.audio.AudioRecorderViewModel
import com.purevoice.recorder.ui.PureVoiceApp
import com.purevoice.recorder.ui.theme.PureVoiceTheme
import java.io.File

class MainActivity : ComponentActivity() {

    private val viewModel: AudioRecorderViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            PureVoiceTheme {
                val context = LocalContext.current
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                var hasRecordPermission by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                    )
                }

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    hasRecordPermission = granted
                    if (!granted) {
                        Toast.makeText(
                            context,
                            "Microphone permission is required to record audio.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

                LaunchedEffect(Unit) {
                    if (!hasRecordPermission) {
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }

                PureVoiceApp(
                    state = uiState,
                    hasRecordPermission = hasRecordPermission,
                    onRequestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onStartRecording = {
                        if (hasRecordPermission) viewModel.startRecording()
                        else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onStopRecording = viewModel::stopRecording,
                    onStartEnrollment = {
                        if (hasRecordPermission) viewModel.startEnrollment()
                        else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onCancelEnrollment = viewModel::cancelEnrollment,
                    onDeleteVoiceprint = viewModel::deleteVoiceprint,
                    onNoiseSuppressionChanged = viewModel::setNoiseSuppressionEnabled,
                    onSpeakerLockChanged = viewModel::setSpeakerLockEnabled,
                    onThresholdChanged = viewModel::setSimilarityThreshold,
                    onAllowBuiltinMicChanged = viewModel::setAllowBuiltinMicForTesting,
                    onPlayRecording = viewModel::playRecording,
                    onDeleteRecording = viewModel::deleteRecording,
                    onShareRecording = { item -> shareRecording(item.file) },
                    onRefreshRecordings = viewModel::refreshRecordings,
                    onClearStatus = viewModel::clearStatus
                )
            }
        }
    }

    private fun shareRecording(file: File) {
        try {
            val uri = FileProvider.getUriForFile(
                this,
                "${BuildConfig.APPLICATION_ID}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                putExtra(Intent.EXTRA_TEXT, "Recorded with PureVoice Recorder")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Share recording"))
        } catch (e: Exception) {
            Toast.makeText(this, "Unable to share file: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
