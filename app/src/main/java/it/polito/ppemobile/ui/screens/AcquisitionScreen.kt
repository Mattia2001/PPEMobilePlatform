package it.polito.ppemobile.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.delay
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import it.polito.ppemobile.models.AcquisitionConfig
import it.polito.ppemobile.models.enums.AcquisitionState
import it.polito.ppemobile.models.enums.ProcessingSegment
import it.polito.ppemobile.models.enums.OffloadingStrategy
import it.polito.ppemobile.ui.components.AcquisitionControls
import it.polito.ppemobile.ui.components.CameraPreview
import it.polito.ppemobile.ui.components.DetectionOverlay
import it.polito.ppemobile.ui.components.InfoPanel
import it.polito.ppemobile.ui.components.ProcessingStatusOverlay
import it.polito.ppemobile.ui.viewmodel.AcquisitionViewModel
import it.polito.ppemobile.ui.components.AcquisitionSummaryCard
import it.polito.ppemobile.ui.components.ShareExportButton

@Composable
fun AcquisitionScreen(
    configuration: AcquisitionConfig?,
    modifier: Modifier = Modifier,
    viewModel: AcquisitionViewModel = viewModel()
) {
    val context = LocalContext.current
    var flashVisible by remember { mutableStateOf(false) }
    LaunchedEffect(viewModel.flashSequence) {
        if (viewModel.flashSequence > 0) {
            flashVisible = true
            delay(220)
            flashVisible = false
        }
    }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Text(
            text = "Acquisition",
            style = MaterialTheme.typography.headlineMedium
        )

        Spacer(modifier = Modifier.height(12.dp))

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (hasCameraPermission) {
                Box(
                    modifier = Modifier.fillMaxSize()
                ) {
                    CameraPreview(
                        modifier = Modifier.fillMaxSize(),
                        analysisResolution = configuration?.videoQuality ?: "1080p",
                        maximumAnalysisFps = configuration?.fps ?: 30,
                        torchPulseSequence = viewModel.flashSequence,
                        onAnalyzerDecision = viewModel::recordAnalyzerDecision,
                        onFrameAvailable = { imageProxy, analyzerArrivalElapsedNs ->
                            viewModel.processFrame(imageProxy, analyzerArrivalElapsedNs)
                        }
                    )

                    DetectionOverlay(
                        detectionResult = viewModel.detectionResult,
                        modifier = Modifier.fillMaxSize()
                    )

                    ProcessingStatusOverlay(
                        processingSegment = if (
                            configuration?.offloadingStrategy == OffloadingStrategy.ALWAYS_OFFLOAD ||
                            (configuration?.offloadingStrategy == OffloadingStrategy.REINFORCEMENT_LEARNING &&
                                viewModel.routingModeRemote)
                        ) ProcessingSegment.REMOTE else ProcessingSegment.LOCAL,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp)
                    )
                    if (configuration?.offloadingStrategy == OffloadingStrategy.REINFORCEMENT_LEARNING) {
                        Text(
                            text = "Adaptive · P(REMOTE): " +
                                (viewModel.routingProbability?.let { "%.3f".format(it) } ?: "warm-up"),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.align(Alignment.TopEnd)
                                .padding(12.dp).background(Color.Black.copy(alpha = .65f)).padding(6.dp)
                        )
                    }
                    if (viewModel.acquisitionState == AcquisitionState.COUNTDOWN) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = viewModel.countdownRemainingSeconds?.takeIf { it > 0 }
                                    ?.let { "Starting in $it" } ?: "Initializing model…",
                                style = MaterialTheme.typography.headlineMedium,
                                color = Color.White,
                                modifier = Modifier.background(Color.Black.copy(alpha = 0.65f)).padding(16.dp)
                            )
                        }
                    }
                    if (flashVisible) {
                        Box(modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.85f)),
                            contentAlignment = Alignment.Center) {
                            Text(viewModel.flashText, style = MaterialTheme.typography.headlineLarge,
                                color = Color.Black)
                        }
                    }
                }
            } else {
                CameraPermissionRequest(
                    onGrantPermissionClick = {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        InfoPanel(
            configuration = configuration,
            metrics = viewModel.metrics,
            processingFps = viewModel.processingFps,
            inferenceTimeMillis = viewModel.lastInferenceTimeMillis,
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
        )

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = "Successes: ${viewModel.frameCounter} · Failed: ${viewModel.failedFrameCounter} · Cancelled: ${viewModel.cancelledFrameCounter}",
            style = MaterialTheme.typography.labelMedium
        )
        viewModel.sessionRemainingSeconds?.let { seconds ->
            Text("Time remaining: ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}",
                style = MaterialTheme.typography.labelLarge)
        }

        viewModel.inferenceError?.let { error ->
            Text(
                text = error,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelMedium
            )
        }

        viewModel.detectionResult?.localExecution?.let { execution ->
            Text(
                text = "Local: ${execution.configuredBackend} configured" +
                    (if (execution.fallbackReason != null) " · fallback (details in JSONL)" else ""),
                style = MaterialTheme.typography.labelMedium
            )
        }

        viewModel.currentAcquisition?.let {
            Text(
                text = when {
                    viewModel.exportInProgress -> "Acquisition stopped; exporting…"
                    viewModel.exportedZipFile != null -> "Acquisition saved"
                    else -> "Acquisition stopped; export pending recovery"
                },
                style = MaterialTheme.typography.labelMedium
            )
        }

        viewModel.exportedZipFile?.let { zipFile ->
            Text(
                text = "Exported ZIP: ${zipFile.name}",
                style = MaterialTheme.typography.labelMedium
            )

            Spacer(modifier = Modifier.height(4.dp))

            ShareExportButton(
                exportedFile = zipFile
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        AcquisitionControls(
            acquisitionState = viewModel.acquisitionState,
            exportInProgress = viewModel.exportInProgress,
            onStartClick = {
                viewModel.startAcquisition(configuration)
            },
            onStopClick = {
                viewModel.stopAcquisition()
            },
            modifier = Modifier.padding(bottom = 20.dp)
        )
    }
}

@Composable
private fun CameraPermissionRequest(
    onGrantPermissionClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Text("Camera permission is required to start the acquisition.")

        Spacer(modifier = Modifier.height(16.dp))

        Button(
            onClick = onGrantPermissionClick
        ) {
            Text("Grant camera permission")
        }
    }
}
