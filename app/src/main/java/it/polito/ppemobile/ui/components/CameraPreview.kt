package it.polito.ppemobile.ui.components

import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.ViewGroup
import androidx.camera.core.CameraSelector
import androidx.camera.core.Camera
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import java.util.concurrent.Executors
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import com.google.common.util.concurrent.ListenableFuture
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Composable
fun CameraPreview(
    modifier: Modifier = Modifier,
    analysisResolution: String = "1080p",
    maximumAnalysisFps: Int = 30,
    torchPulseSequence: Int = 0,
    onAnalyzerDecision: (Boolean) -> Unit = {},
    onFrameAvailable: (ImageProxy, Long) -> Unit = { _, _ -> }
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }

    LaunchedEffect(torchPulseSequence) {
        if (torchPulseSequence == 0) return@LaunchedEffect
        val camera = boundCamera ?: run {
            Log.w("CameraPreview", "Torch cue skipped: camera not bound")
            return@LaunchedEffect
        }
        if (!camera.cameraInfo.hasFlashUnit()) {
            Log.w("CameraPreview", "Torch cue skipped: no flash unit")
            return@LaunchedEffect
        }
        try {
            camera.cameraControl.enableTorch(true).awaitCompletion()
            // The cue is visual only; monotonic session timestamps remain authoritative.
            delay(200)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Log.w("CameraPreview", "Torch cue failed", exception)
        } finally {
            camera.cameraControl.enableTorch(false)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            boundCamera?.cameraControl?.enableTorch(false)
            boundCamera = null
            cameraExecutor.shutdown()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            val targetResolution = analysisResolution.toCameraSize()
            val resolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        targetResolution,
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                    )
                )
                .build()
            val minimumFrameIntervalNanos = 1_000_000_000L / maximumAnalysisFps.coerceAtLeast(1)
            var lastAnalyzedNanos = 0L
            val previewView = PreviewView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }

            val cameraProviderFuture = ProcessCameraProvider.getInstance(context)

            cameraProviderFuture.addListener({
                val imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                    .also { analysis ->
                        analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                            try {
                                val now = SystemClock.elapsedRealtimeNanos()
                                val passedRateGate = now - lastAnalyzedNanos >= minimumFrameIntervalNanos
                                onAnalyzerDecision(passedRateGate)
                                if (passedRateGate) {
                                    lastAnalyzedNanos = now
                                    onFrameAvailable(imageProxy, now)
                                }
                            } finally {
                                imageProxy.close()
                            }
                        }
                    }

                val cameraProvider = cameraProviderFuture.get()

                val preview = Preview.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .build()
                    .also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

                try {
                    cameraProvider.unbindAll()
                    boundCamera = cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        cameraSelector,
                        preview,
                        imageAnalysis
                    )
                } catch (exception: Exception) {
                    exception.printStackTrace()
                }
            }, ContextCompat.getMainExecutor(context))

            previewView
        }
    )
}

private suspend fun ListenableFuture<Void>.awaitCompletion() {
    suspendCancellableCoroutine<Unit> { continuation ->
        addListener({
            try {
                get()
                if (continuation.isActive) continuation.resume(Unit)
            } catch (exception: ExecutionException) {
                if (continuation.isActive) continuation.resumeWithException(exception.cause ?: exception)
            } catch (exception: Exception) {
                if (continuation.isActive) continuation.resumeWithException(exception)
            }
        }, Executor { command -> command.run() })
    }
}

private fun String.toCameraSize(): Size = when (this) {
    "720p" -> Size(1280, 720)
    "4K" -> Size(3840, 2160)
    else -> Size(1920, 1080)
}
