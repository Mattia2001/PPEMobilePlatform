package it.polito.ppemobile.ui.viewmodel

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import it.polito.ppemobile.domain.AcquisitionManager
import it.polito.ppemobile.domain.FrameAttempt
import it.polito.ppemobile.domain.QualityStateTracker
import it.polito.ppemobile.inference.FrameProcessor
import it.polito.ppemobile.inference.LocalModelCatalog
import it.polito.ppemobile.inference.AdaptiveRoutingController
import it.polito.ppemobile.inference.RecurrentRoutingPolicy
import it.polito.ppemobile.inference.RemoteBoxFlow
import it.polito.ppemobile.metrics.DeviceMetricsSampler
import it.polito.ppemobile.models.Acquisition
import it.polito.ppemobile.models.AcquisitionConfig
import it.polito.ppemobile.models.DetectionResult
import it.polito.ppemobile.models.FrameResult
import it.polito.ppemobile.models.FrameOutcome
import it.polito.ppemobile.models.FrameFailure
import it.polito.ppemobile.models.MetricsSnapshot
import it.polito.ppemobile.models.TimingMark
import it.polito.ppemobile.models.enums.AcquisitionState
import it.polito.ppemobile.models.enums.CVModel
import it.polito.ppemobile.models.enums.LocalAcceleration
import it.polito.ppemobile.models.enums.LocalQuantization
import it.polito.ppemobile.models.enums.PPEType
import it.polito.ppemobile.models.enums.OffloadingStrategy
import it.polito.ppemobile.models.enums.ProcessingSegment
import it.polito.ppemobile.models.enums.Runtime
import it.polito.ppemobile.remote.RemoteInferenceClient
import it.polito.ppemobile.remote.RemoteRequestException
import it.polito.ppemobile.storage.AppSettingsStore
import it.polito.ppemobile.storage.StorageManager
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class AcquisitionViewModel(application: Application) : AndroidViewModel(application) {

    private val metricsSampler = DeviceMetricsSampler(application.applicationContext)
    private val exportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val batterySampleLock = Any()
    private var batterySamplingJob: Job? = null
    private var preparationJob: Job? = null
    private var autoStopJob: Job? = null
    @Volatile private var sessionDeadlineElapsedNs: Long? = null
    private var sessionStartElapsedNs: Long? = null
    private val frameProcessor = FrameProcessor(application.applicationContext)
    private val acquisitionManager = AcquisitionManager()
    private val qualityState = QualityStateTracker()
    private val storageManager = StorageManager(application.applicationContext)
    private val appSettingsStore = AppSettingsStore(application.applicationContext)
    private val remoteRequestInFlight = AtomicBoolean(false)
    @Volatile private var acquisitionGeneration = 0L
    private val recentFrameTimes = ArrayDeque<Long>()
    private var activeConfiguration: AcquisitionConfig? = null
    private var remoteClient = RemoteInferenceClient(appSettingsStore.loadRemoteServer().baseUrl)
    private var adaptiveController: AdaptiveRoutingController? = null
    private var remoteBoxFlow: RemoteBoxFlow? = null
    private var nextCameraTick = 0L
    private var visibleRemoteRaw: DetectionResult? = null
    @Volatile private var latestVisibleResult: DetectionResult? = null
    @Volatile private var latestVisibleLkApplied = false
    private var nextRoutingSample = 0
    private var lastRoutingSampleNs: Long? = null

    var acquisitionState by mutableStateOf(AcquisitionState.IDLE)
        private set
    var metrics by mutableStateOf<MetricsSnapshot?>(null)
        private set
    var detectionResult by mutableStateOf<DetectionResult?>(null)
        private set
    var currentAcquisition by mutableStateOf<Acquisition?>(null)
        private set
    var frameCounter by mutableStateOf(0)
        private set
    var failedFrameCounter by mutableStateOf(0)
        private set
    var cancelledFrameCounter by mutableStateOf(0)
        private set
    var exportedZipFile by mutableStateOf<File?>(null)
        private set
    var modelReady by mutableStateOf(false)
        private set
    var inferenceError by mutableStateOf<String?>(null)
        private set
    var lastInferenceTimeMillis by mutableStateOf<Long?>(null)
        private set
    var processingFps by mutableStateOf<Float?>(null)
        private set
    var countdownRemainingSeconds by mutableStateOf<Int?>(null)
        private set
    var sessionRemainingSeconds by mutableStateOf<Int?>(null)
        private set
    var flashSequence by mutableStateOf(0)
        private set
    var flashText by mutableStateOf("")
        private set
    var exportInProgress by mutableStateOf(false)
        private set
    var routingModeRemote by mutableStateOf(false)
        private set
    var routingProbability by mutableStateOf<Double?>(null)
        private set

    private val frameResults = mutableStateListOf<FrameResult>()

    init {
        viewModelScope.launch {
            while (true) {
                metrics = metricsSampler.sample()
                delay(1000)
            }
        }
    }

    fun startAcquisition(configuration: AcquisitionConfig?) {
        if (configuration == null || exportInProgress || acquisitionState == AcquisitionState.RUNNING ||
            acquisitionState == AcquisitionState.COUNTDOWN) return
        if (configuration.countdownSeconds !in 0..120 ||
            configuration.durationSeconds?.let { it !in 1..7200 } == true) {
            inferenceError = "Invalid countdown or acquisition duration."
            return
        }
        val unsupportedReason = when {
            configuration.offloadingStrategy != OffloadingStrategy.ALWAYS_OFFLOAD &&
                !LocalModelCatalog.isAvailable(configuration.cvModel) ->
                "The selected model artifact is not available in this build."
            configuration.offloadingStrategy != OffloadingStrategy.ALWAYS_OFFLOAD &&
                configuration.runtime != Runtime.TFLITE ->
                "Select TensorFlow Lite for local inference."
            configuration.offloadingStrategy == OffloadingStrategy.ALWAYS_OFFLOAD &&
                configuration.runtime != Runtime.REMOTE_SERVER ->
                "Select Remote Server for Always Offload."
            configuration.offloadingStrategy != OffloadingStrategy.ALWAYS_LOCAL &&
                (configuration.remoteHost.isNullOrBlank() ||
                    configuration.remotePort?.let { it in 1..65535 } != true ||
                    configuration.remoteModelId.isNullOrBlank() ||
                    configuration.remoteModelVersion.isNullOrBlank() ||
                    configuration.remoteModelSha256?.matches(Regex("[a-fA-F0-9]{64}")) != true) ->
                "Select a ready remote model with a verified checkpoint hash."
            configuration.offloadingStrategy == OffloadingStrategy.REINFORCEMENT_LEARNING &&
                !configuration.adaptiveExploratory &&
                (configuration.cvModel != CVModel.YOLO26N_V2 ||
                    configuration.localAcceleration != LocalAcceleration.NPU ||
                    configuration.localQuantization != LocalQuantization.FP32 ||
                    configuration.fps != 30 || configuration.videoQuality != "720p" ||
                    configuration.compressionLevel != 80 ||
                    configuration.selectedPPEs.toSet() != setOf(PPEType.HELMET, PPEType.SAFETY_VEST, PPEType.GLOVES) ||
                    configuration.remoteModelId != "yolo26n-ppe-v2-960" ||
                    !configuration.remoteModelSha256.equals(REMOTE_MODEL_SHA256, ignoreCase = true)) ->
                "Adaptive pilot requires YOLO26n 640 FP32 NPU, the frozen 960 remote checkpoint, 720p/30 FPS, JPEG80 and helmet/vest/gloves."
            configuration.offloadingStrategy !in setOf(
                OffloadingStrategy.ALWAYS_LOCAL,
                OffloadingStrategy.ALWAYS_OFFLOAD,
                OffloadingStrategy.REINFORCEMENT_LEARNING
            ) -> "The selected adaptive strategy is not implemented yet."
            else -> null
        }
        if (unsupportedReason != null) {
            inferenceError = unsupportedReason
            return
        }

        val modelSelectionFailure = if (configuration.offloadingStrategy != OffloadingStrategy.ALWAYS_OFFLOAD) {
            runCatching { frameProcessor.selectModel(configuration.cvModel, configuration.localAcceleration, configuration.localQuantization) }.exceptionOrNull()
        } else {
            null
        }
        if (modelSelectionFailure != null) {
            inferenceError = "Model selection failed: ${modelSelectionFailure.message}"
            return
        }

        val adaptiveInitialization = if (configuration.offloadingStrategy == OffloadingStrategy.REINFORCEMENT_LEARNING)
            runCatching {
                val policy = RecurrentRoutingPolicy.load(getApplication())
                require(policy.checkpointSha256 == POLICY_CHECKPOINT_SHA256 &&
                    policy.normalizerSha256 == POLICY_NORMALIZER_SHA256) {
                    "Adaptive checkpoint/normalizer identity mismatch"
                }
                AdaptiveRoutingController(policy).also { it.reset() }
            } else Result.success(null)
        if (adaptiveInitialization.isFailure) {
            inferenceError = "Adaptive policy or tracker unavailable: ${adaptiveInitialization.exceptionOrNull()?.message}"
            return
        }

        detectionResult = null
        currentAcquisition = null
        frameResults.clear()
        frameCounter = 0
        failedFrameCounter = 0
        cancelledFrameCounter = 0
        exportedZipFile = null
        lastInferenceTimeMillis = null
        processingFps = null
        recentFrameTimes.clear()
        remoteRequestInFlight.set(false)
        remoteBoxFlow?.close()
        adaptiveController = adaptiveInitialization.getOrNull()
        remoteBoxFlow = if (configuration.offloadingStrategy != OffloadingStrategy.ALWAYS_LOCAL &&
            configuration.lucasKanadeEnabled) {
            runCatching { RemoteBoxFlow() }.getOrElse { error ->
                inferenceError = "Lucas–Kanade unavailable: ${error.message}"
                return
            }
        } else null
        nextCameraTick = 0L
        visibleRemoteRaw = null
        latestVisibleResult = null
        latestVisibleLkApplied = false
        nextRoutingSample = 0
        lastRoutingSampleNs = null
        routingModeRemote = false
        routingProbability = null
        acquisitionGeneration++
        qualityState.reset()
        activeConfiguration = configuration
        remoteClient = if (configuration.offloadingStrategy != OffloadingStrategy.ALWAYS_LOCAL) {
            RemoteInferenceClient("http://${configuration.remoteHost}:${configuration.remotePort}")
        } else RemoteInferenceClient(appSettingsStore.loadRemoteServer().baseUrl)
        modelReady = configuration.offloadingStrategy == OffloadingStrategy.ALWAYS_OFFLOAD
        inferenceError = null
        sessionStartElapsedNs = null
        sessionDeadlineElapsedNs = null
        sessionRemainingSeconds = null
        countdownRemainingSeconds = configuration.countdownSeconds
        acquisitionState = AcquisitionState.COUNTDOWN
        val generation = acquisitionGeneration
        preparationJob = viewModelScope.launch {
            val warmUp = if (configuration.offloadingStrategy != OffloadingStrategy.ALWAYS_OFFLOAD) {
                async(Dispatchers.Default) {
                    runCatching { frameProcessor.warmUp(configuration.cvModel) }.exceptionOrNull()
                }
            } else null
            val countdownEndNs = SystemClock.elapsedRealtimeNanos() + configuration.countdownSeconds * 1_000_000_000L
            while (generation == acquisitionGeneration) {
                val remainingNs = countdownEndNs - SystemClock.elapsedRealtimeNanos()
                if (remainingNs <= 0) break
                countdownRemainingSeconds = ((remainingNs + 999_999_999L) / 1_000_000_000L).toInt()
                delay(minOf(remainingNs / 1_000_000L, 200L).coerceAtLeast(1L))
            }
            if (generation != acquisitionGeneration) return@launch
            countdownRemainingSeconds = 0
            val warmUpFailure = warmUp?.await()
            if (generation != acquisitionGeneration) return@launch
            if (warmUpFailure != null) {
                acquisitionState = AcquisitionState.STOPPED
                activeConfiguration = null
                inferenceError = "Model initialization failed: ${warmUpFailure.message ?: warmUpFailure.javaClass.simpleName}"
                Log.e(TAG, "Model warm-up failed", warmUpFailure)
                return@launch
            }
            beginTimedSession(configuration, generation)
        }
    }

    private fun beginTimedSession(configuration: AcquisitionConfig, generation: Long) {
        if (generation != acquisitionGeneration || acquisitionState != AcquisitionState.COUNTDOWN) return
        val newAcquisition = acquisitionManager.start(configuration, generation)
        val journalFailure = runCatching { storageManager.beginRecoveryJournal(newAcquisition) }.exceptionOrNull()
        if (journalFailure != null) {
            acquisitionManager.stop()
            activeConfiguration = null
            acquisitionState = AcquisitionState.STOPPED
            inferenceError = "Could not start recoverable acquisition: ${journalFailure.message}"
            return
        }
        val startNs = SystemClock.elapsedRealtimeNanos()
        sessionStartElapsedNs = startNs
        sessionDeadlineElapsedNs = configuration.durationSeconds?.let { startNs + it * 1_000_000_000L }
        sessionRemainingSeconds = configuration.durationSeconds
        acquisitionState = AcquisitionState.RUNNING
        modelReady = true
        startBatterySampling(generation)
        signalFlash("START")
        autoStopJob = configuration.durationSeconds?.let {
            viewModelScope.launch {
                while (generation == acquisitionGeneration && acquisitionState == AcquisitionState.RUNNING) {
                    val remainingNs = requireNotNull(sessionDeadlineElapsedNs) - SystemClock.elapsedRealtimeNanos()
                    if (remainingNs <= 0) break
                    sessionRemainingSeconds = ((remainingNs + 999_999_999L) / 1_000_000_000L).toInt()
                    delay(minOf(remainingNs / 1_000_000L, 200L).coerceAtLeast(1L))
                }
                if (generation == acquisitionGeneration && acquisitionState == AcquisitionState.RUNNING) {
                    stopAcquisition("DURATION_REACHED")
                }
            }
        }
    }

    fun stopAcquisition(reason: String = "MANUAL") {
        if (acquisitionState == AcquisitionState.COUNTDOWN) {
            acquisitionGeneration++
            preparationJob?.cancel()
            preparationJob = null
            activeConfiguration = null
            remoteBoxFlow?.close(); remoteBoxFlow = null; adaptiveController = null
            latestVisibleResult = null
            latestVisibleLkApplied = false
            countdownRemainingSeconds = null
            acquisitionState = AcquisitionState.STOPPED
            return
        }
        if (acquisitionState != AcquisitionState.RUNNING) return
        val stopNs = SystemClock.elapsedRealtimeNanos()
        autoStopJob?.cancel()
        autoStopJob = null
        sessionRemainingSeconds = null
        val acquisition = synchronized(acquisitionManager) {
            val wasRunning = acquisitionState == AcquisitionState.RUNNING
            acquisitionState = AcquisitionState.STOPPED
            sessionDeadlineElapsedNs = null
            acquisitionGeneration++
            if (wasRunning) stopBatterySampling()
            activeConfiguration = null
            acquisitionManager.stop().also {
                acquisitionManager.getFrames().filter { frame -> frame.outcome == FrameOutcome.CANCELLED }
                    .forEach(storageManager::appendRecoveryRecord)
            }?.copy(stopReason = reason, sessionStartElapsedNs = sessionStartElapsedNs,
                sessionStopElapsedNs = stopNs)
        }
        signalFlash("END")
        currentAcquisition = acquisition
        failedFrameCounter = acquisition?.summary?.failedFrames ?: 0
        cancelledFrameCounter = acquisition?.summary?.cancelledFrames ?: 0
        detectionResult = null
        remoteBoxFlow?.close(); remoteBoxFlow = null; adaptiveController = null
        visibleRemoteRaw = null
        latestVisibleResult = null
        latestVisibleLkApplied = false

        if (acquisition != null) {
            val frames = acquisitionManager.getFrames()
            exportInProgress = true
            exportScope.launch {
                    val journalWarning = runCatching { storageManager.flushRecoveryJournal() }
                        .getOrElse { it.message ?: it.javaClass.simpleName }
                    val export = if (journalWarning == null) {
                        runCatching { storageManager.exportAcquisition(acquisition, frames) }
                    } else {
                        Result.failure(IllegalStateException("Recovery journal incomplete: $journalWarning"))
                    }
                    storageManager.releaseRecoveryJournal(export.isSuccess)
                    withContext(Dispatchers.Main) {
                        exportedZipFile = export.getOrNull()
                        exportInProgress = false
                        if (export.isFailure) {
                            inferenceError = "Export failed; recovery journal retained: ${export.exceptionOrNull()?.message}"
                        }
                    }
            }
        }
    }

    private fun signalFlash(label: String) {
        flashText = label
        flashSequence++
    }

    private fun startBatterySampling(generation: Long) {
        batterySamplingJob?.cancel()
        synchronized(batterySampleLock) {
            // Sampling begins at the measured session start, after countdown and warm-up.
            storageManager.appendRecoveryBatterySample(metricsSampler.sampleBattery())
        }
        batterySamplingJob = viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                delay(1000)
                synchronized(batterySampleLock) {
                    if (generation != acquisitionGeneration || acquisitionState != AcquisitionState.RUNNING) {
                        return@launch
                    }
                    storageManager.appendRecoveryBatterySample(metricsSampler.sampleBattery())
                }
            }
        }
    }

    private fun stopBatterySampling() {
        synchronized(batterySampleLock) {
            batterySamplingJob?.cancel()
            batterySamplingJob = null
            storageManager.appendRecoveryBatterySample(metricsSampler.sampleBattery())
        }
    }

    /** Called serially by CameraX's dedicated analyzer executor. */
    fun recordAnalyzerDecision(passedRateGate: Boolean) = acquisitionManager.recordAnalyzerDecision(passedRateGate)

    private fun decisionContext(nowNs: Long) = qualityState.snapshot(nowNs).let { base ->
        val controller = adaptiveController ?: return@let base
        val flow = remoteBoxFlow
        base.copy(
            adaptiveDecisionElapsedNs = controller.lastDecisionElapsedNs,
            adaptiveRemoteProbability = controller.lastProbability,
            adaptiveModeRemote = controller.isRemoteMode(),
            adaptiveObservation21 = controller.lastDecisionObservation?.toList(),
            lkEnabled = flow != null,
            lkStepMs = flow?.lastStepMs,
            lkCatchupMs = flow?.lastCatchupMs,
            lkExpiredResponses = flow?.expiredResponses
        )
    }

    /** Samples the current clean camera image and the overlay visible *before* the new request. */
    private fun recordRoutingDecision(imageProxy: ImageProxy, nowNs: Long,
        routeRemote: Boolean, probability: Double?, observation: DoubleArray?,
        kind: String, visibleBeforeDecision: DetectionResult?): String? {
        val sampleNumber = ++nextRoutingSample
        val imagePath = "images/decision_%06d.jpg".format(sampleNumber)
        val captureStarted = SystemClock.elapsedRealtimeNanos()
        val jpeg = runCatching { remoteClient.encodeFrame(imageProxy, 90).bytes }
            .onFailure { Log.e(TAG, "Decision image capture failed", it) }.getOrNull()
        val reference = if (jpeg != null) imagePath else null
        val source = qualityState.snapshot(nowNs)
        val detections = visibleBeforeDecision?.postNmsDetections?.let { boxes ->
            JSONArray(boxes.map { box -> JSONObject().apply {
                put("detectionId", box.detectionId)
                put("className", box.className)
                put("confidence", box.confidence)
                put("associatedPersonId", box.associatedPersonId ?: JSONObject.NULL)
                put("boxNormalized", JSONObject().apply {
                    put("x", box.boxNormalized.x)
                    put("y", box.boxNormalized.y)
                    put("width", box.boxNormalized.width)
                    put("height", box.boxNormalized.height)
                })
            } })
        }
        val record = JSONObject().apply {
            put("schemaVersion", 12)
            put("sampleIndex", sampleNumber)
            put("decisionElapsedNs", nowNs)
            put("decisionWallTimeMs", System.currentTimeMillis())
            put("cameraSensorTimestampNs", imageProxy.imageInfo.timestamp)
            put("kind", kind)
            put("route", if (routeRemote) "REMOTE" else "LOCAL")
            put("pRemote", probability ?: JSONObject.NULL)
            put("observation21", observation?.let { JSONArray(it.toList()) } ?: JSONObject.NULL)
            put("imageReference", reference ?: JSONObject.NULL)
            put("imageCaptureMs", (SystemClock.elapsedRealtimeNanos() - captureStarted) / 1e6)
            put("imageCaptureError", jpeg?.let { JSONObject.NULL } ?: "JPEG_CAPTURE_FAILED")
            put("visibleSourceFrameId", source.sourceFrameId ?: JSONObject.NULL)
            put("visibleSourceSegment", source.sourceProcessingSegment ?: JSONObject.NULL)
            put("visibleSourceAdmissionAgeMs", source.sourceAdmissionAgeMs ?: JSONObject.NULL)
            put("visibleDetections", detections ?: JSONObject.NULL)
            put("visibleLkApplied", latestVisibleLkApplied)
            put("lkEnabled", remoteBoxFlow != null)
            put("lkStepMs", remoteBoxFlow?.lastStepMs ?: JSONObject.NULL)
            put("lkExpiredResponses", remoteBoxFlow?.expiredResponses ?: JSONObject.NULL)
        }
        storageManager.appendRoutingDecision(record, jpeg)
        return reference
    }

    fun processFrame(imageProxy: ImageProxy, analyzerArrivalElapsedNs: Long? = null) {
        val generation = acquisitionGeneration
        val deadline = sessionDeadlineElapsedNs
        if (deadline != null && SystemClock.elapsedRealtimeNanos() >= deadline) return
        if (acquisitionState != AcquisitionState.RUNNING) {
            acquisitionManager.recordOtherPreAdmissionSkip(generation)
            return
        }
        val configuration = activeConfiguration ?: run {
            acquisitionManager.recordOtherPreAdmissionSkip(generation)
            return
        }
        if (configuration.offloadingStrategy == OffloadingStrategy.REINFORCEMENT_LEARNING) {
            val controller = adaptiveController ?: return
            val nowNs = analyzerArrivalElapsedNs ?: SystemClock.elapsedRealtimeNanos()
            val cameraTick = nextCameraTick++
            try {
                remoteBoxFlow?.let { flow ->
                    flow.push(cameraTick, imageProxy)
                    if (controller.isRemoteMode()) {
                        flow.boxes()?.let { boxes ->
                            controller.updateRemoteBoxes(boxes)
                            visibleRemoteRaw?.let { raw ->
                                flow.displayResult(raw, boxes).also { moved ->
                                    detectionResult = moved
                                    latestVisibleResult = moved
                                    latestVisibleLkApplied = true
                                }
                            }
                        }
                    }
                }
                val visibleBeforeDecision = latestVisibleResult
                val route = controller.tick(nowNs)
                val sampledImage = if (cameraTick == 0L || route.probability != null)
                    recordRoutingDecision(imageProxy, nowNs, route.remote, route.probability,
                        controller.lastDecisionObservation ?: controller.observation(nowNs),
                        if (route.probability == null) "FORCED_FIRST_LOCAL" else "ADAPTIVE_POLICY",
                        visibleBeforeDecision)
                else null
                routingModeRemote = route.remote
                if (route.probability != null) {
                    routingProbability = route.probability
                    Log.i(TAG, "RL decision pRemote=${route.probability} mode=${if (route.remote) "REMOTE" else "LOCAL"} " +
                        "switched=${route.switched} lkMs=${remoteBoxFlow?.lastStepMs}")
                }
                if (route.switched) {
                    remoteBoxFlow?.clearActive()
                    visibleRemoteRaw = null
                }
                if (route.remote) {
                    processRemoteFrame(imageProxy, configuration, generation, analyzerArrivalElapsedNs,
                        cameraTick, sampledImage)
                } else processLocalFrame(imageProxy, configuration, generation, analyzerArrivalElapsedNs,
                    sampledImage)
            } catch (exception: Exception) {
                Log.e(TAG, "Adaptive routing failed", exception)
                inferenceError = "Adaptive routing failed: ${exception.message}"
                stopAcquisition("ADAPTIVE_ROUTING_ERROR")
            }
        } else if (configuration.offloadingStrategy == OffloadingStrategy.ALWAYS_OFFLOAD) {
            val nowNs = analyzerArrivalElapsedNs ?: SystemClock.elapsedRealtimeNanos()
            val cameraTick = nextCameraTick++
            try {
                remoteBoxFlow?.let { flow ->
                    flow.push(cameraTick, imageProxy)
                    flow.boxes()?.let { boxes ->
                        visibleRemoteRaw?.let { raw ->
                            flow.displayResult(raw, boxes).also { moved ->
                                detectionResult = moved
                                latestVisibleResult = moved
                                latestVisibleLkApplied = true
                            }
                        }
                    }
                }
                val sampledImage = if (lastRoutingSampleNs == null ||
                    nowNs - requireNotNull(lastRoutingSampleNs) >= 1_000_000_000L) {
                    lastRoutingSampleNs = nowNs
                    recordRoutingDecision(imageProxy, nowNs, true, null, null,
                        "STATIC_REMOTE", latestVisibleResult)
                } else null
                processRemoteFrame(imageProxy, configuration, generation, analyzerArrivalElapsedNs,
                    cameraTick.takeIf { remoteBoxFlow != null }, sampledImage)
            } catch (exception: Exception) {
                Log.e(TAG, "Remote tracking or sampling failed", exception)
                inferenceError = "Remote tracking failed: ${exception.message}"
                stopAcquisition("REMOTE_TRACKING_ERROR")
            }
        } else {
            val nowNs = analyzerArrivalElapsedNs ?: SystemClock.elapsedRealtimeNanos()
            val sampledImage = if (lastRoutingSampleNs == null ||
                nowNs - requireNotNull(lastRoutingSampleNs) >= 1_000_000_000L) {
                lastRoutingSampleNs = nowNs
                recordRoutingDecision(imageProxy, nowNs, false, null, null,
                    "STATIC_LOCAL", latestVisibleResult)
            } else null
            processLocalFrame(imageProxy, configuration, generation, analyzerArrivalElapsedNs,
                sampledImage)
        }
    }

    private fun processLocalFrame(imageProxy: ImageProxy, configuration: AcquisitionConfig, generation: Long,
        analyzerArrivalElapsedNs: Long?, imageReference: String? = null) {
        val attempt = acquisitionManager.beginAttempt(ProcessingSegment.LOCAL, metrics ?: metricsSampler.sample(), generation,
            imageProxy.imageInfo.timestamp, analyzerArrivalElapsedNs,
            decisionContext(SystemClock.elapsedRealtimeNanos())) ?: run {
            acquisitionManager.recordOtherPreAdmissionSkip(generation)
            return
        }
        val timestampGeneration = attempt.timestampMs
        val startedNanos = attempt.startedNanos

        try {
            val result = frameProcessor.processFrame(
                imageProxy = imageProxy,
                selectedPPEs = configuration.selectedPPEs.toSet(),
                timing = attempt.timing
            )
            attempt.timing.mark(TimingMark.PIPELINE_COMPLETE)
            val inferenceTime = (SystemClock.elapsedRealtimeNanos() - startedNanos) / 1_000_000L
            val metricsSnapshot = metrics ?: metricsSampler.sample()

            viewModelScope.launch {
                if (acquisitionState != AcquisitionState.RUNNING || generation != acquisitionGeneration) return@launch
                val publicationNs = SystemClock.elapsedRealtimeNanos()
                val visible = adaptiveController?.publish(attempt.startedNanos, publicationNs,
                    ProcessingSegment.LOCAL, result) ?: true
                val enrichedResult = if (visible) qualityState.publish(attempt.frameId, ProcessingSegment.LOCAL,
                    attempt.startedNanos, publicationNs, result) else result
                if (visible) {
                    detectionResult = enrichedResult
                    latestVisibleResult = enrichedResult
                    latestVisibleLkApplied = false
                }
                if (visible) attempt.timing.mark(TimingMark.RESULT_PUBLISHED)
                inferenceError = null
                modelReady = true
                lastInferenceTimeMillis = inferenceTime
                updateLiveFps(SystemClock.elapsedRealtime())

                val frameResult = FrameResult(
                    frameId = attempt.frameId,
                    timestampGeneration = timestampGeneration,
                    inferenceTime = inferenceTime,
                    displayTime = System.currentTimeMillis(),
                    imageReference = imageReference,
                    processingSegment = ProcessingSegment.LOCAL,
                    detectionResult = enrichedResult,
                    complexity = null,
                    inOrder = visible,
                    metricsSnapshot = metricsSnapshot,
                    remoteInference = null,
                    attemptDurationMs = inferenceTime,
                    attemptCompletedTimestampMs = System.currentTimeMillis(),
                    timingTrace = attempt.timing.finish(),
                    decisionContext = attempt.decisionContext
                )
                if (!completeAttemptAndJournal(attempt, frameResult)) return@launch
                frameResults.add(frameResult)
                frameCounter = frameResults.size
                if (frameCounter == 1 || frameCounter % LOG_EVERY_FRAMES == 0) {
                    val diagnostics = result.inferenceDiagnostics
                    Log.i(
                        TAG,
                        "frame=${frameResult.frameId}, latency=${inferenceTime}ms, " +
                            "persons=${result.persons.size}, " +
                            "ppe=${result.persons.sumOf { it.ppeDetections.size }}, " +
                            "maxScores=${diagnostics?.maxConfidenceByClass}, " +
                            "candidates=${diagnostics?.candidatesAboveThreshold}, " +
                            "afterNms=${diagnostics?.detectionsAfterNms}"
                    )
                }
            }
        } catch (exception: Exception) {
            viewModelScope.launch {
                recordFailure(attempt, exception, "LOCAL_PIPELINE")
                if (generation == acquisitionGeneration) {
                    detectionResult = null
                    inferenceError = "Inference failed: ${exception.message ?: exception.javaClass.simpleName}"
                }
                Log.e(TAG, "Frame inference failed", exception)
            }
        }
    }

    private fun processRemoteFrame(imageProxy: ImageProxy, configuration: AcquisitionConfig, generation: Long,
        analyzerArrivalElapsedNs: Long?, cameraTick: Long? = null,
        imageReference: String? = null) {
        if (!remoteRequestInFlight.compareAndSet(false, true)) {
            acquisitionManager.recordRemoteInFlightSkip(generation)
            return
        }
        val requestClient = remoteClient
        val attempt = acquisitionManager.beginAttempt(ProcessingSegment.REMOTE, metrics ?: metricsSampler.sample(), generation,
            imageProxy.imageInfo.timestamp, analyzerArrivalElapsedNs,
            decisionContext(SystemClock.elapsedRealtimeNanos()))
        if (attempt == null) {
            acquisitionManager.recordOtherPreAdmissionSkip(generation)
            remoteRequestInFlight.set(false)
            return
        }
        adaptiveController?.remoteStarted()
        val frameIndex = attempt.sequence
        val frameId = attempt.frameId
        val timestampGeneration = attempt.timestampMs
        val pipelineStarted = attempt.startedNanos
        val encodedFrame = try {
            requestClient.encodeFrame(imageProxy, configuration.compressionLevel).also {
                attempt.timing.mark(TimingMark.JPEG_ENCODE_END)
            }
        } catch (exception: Exception) {
            recordFailure(attempt, exception, "ENCODE")
            if (generation == acquisitionGeneration) {
                remoteRequestInFlight.set(false)
                adaptiveController?.remoteFinished()
                detectionResult = null
                inferenceError = "JPEG encoding failed: ${exception.message ?: exception.javaClass.simpleName}"
            }
            Log.e(TAG, "Remote frame encoding failed", exception)
            return
        }
        val metricsAtCapture = attempt.metrics
        val selectedClasses = buildList {
            add("person")
            configuration.selectedPPEs.forEach { ppe ->
                when (ppe.name) {
                    "HELMET" -> add("helmet")
                    "SAFETY_VEST" -> add("safety_vest")
                    "GLOVES" -> add("gloves")
                    "BOOTS", "SHOES" -> add("safety_boots")
                }
            }
        }.distinct()

        viewModelScope.launch {
            try {
                val remoteResult = withContext(Dispatchers.IO) {
                    requestClient.infer(
                        encodedFrame = encodedFrame,
                        frameId = frameId,
                        sequenceNumber = frameIndex,
                        captureTimestampMs = timestampGeneration,
                        modelId = requireNotNull(configuration.remoteModelId),
                        expectedModelVersion = requireNotNull(configuration.remoteModelVersion),
                        expectedModelSha256 = requireNotNull(configuration.remoteModelSha256),
                        selectedClasses = selectedClasses,
                        timing = attempt.timing
                    )
                }
                if (acquisitionState != AcquisitionState.RUNNING || generation != acquisitionGeneration) return@launch
                attempt.timing.mark(TimingMark.PIPELINE_COMPLETE)
                val endToEndMs = (SystemClock.elapsedRealtimeNanos() - pipelineStarted) / 1_000_000L
                val networkStatus = metricsAtCapture.networkStatus.copy(
                    rtt = null,
                    uploadedBytes = remoteResult.metrics.encodedBytes,
                    downloadedBytes = remoteResult.metrics.responseBytes
                )
                val flow = remoteBoxFlow
                val rawResult = remoteResult.detectionResult
                adaptiveController?.remoteFinished()
                val eligible = adaptiveController?.canPublish(attempt.startedNanos,
                    ProcessingSegment.REMOTE) ?: true
                val moved = if (eligible && cameraTick != null && flow != null) {
                    val boxes = rawResult.postNmsDetections
                    if (boxes != null && flow.arrival(cameraTick, boxes)) flow.boxes()
                    else { flow.clearActive(); null }
                } else null
                val candidate = if (moved != null && flow != null)
                    flow.displayResult(rawResult, moved) else rawResult
                val publicationNs = SystemClock.elapsedRealtimeNanos()
                // A response older than the LK ring is still publishable as raw boxes.
                // The decision journal marks it as untracked, rather than silently hiding it.
                val visible = eligible && (adaptiveController?.publish(attempt.startedNanos, publicationNs,
                        ProcessingSegment.REMOTE, candidate) ?: true)
                val enrichedResult = if (visible) qualityState.publish(frameId, ProcessingSegment.REMOTE,
                    attempt.startedNanos, publicationNs, candidate) else candidate
                if (visible) attempt.timing.mark(TimingMark.RESULT_PUBLISHED)
                val frameResult = FrameResult(
                    frameId = frameId,
                    timestampGeneration = timestampGeneration,
                    inferenceTime = endToEndMs,
                    displayTime = System.currentTimeMillis(),
                    imageReference = imageReference,
                    processingSegment = ProcessingSegment.REMOTE,
                    detectionResult = enrichedResult,
                    complexity = null,
                    inOrder = visible,
                    metricsSnapshot = metricsAtCapture.copy(networkStatus = networkStatus),
                    remoteInference = remoteResult.metrics,
                    attemptDurationMs = endToEndMs,
                    attemptCompletedTimestampMs = System.currentTimeMillis(),
                    timingTrace = attempt.timing.finish(),
                    decisionContext = attempt.decisionContext
                )
                if (!completeAttemptAndJournal(attempt, frameResult)) return@launch
                if (visible) {
                    detectionResult = enrichedResult
                    latestVisibleResult = enrichedResult
                    latestVisibleLkApplied = moved != null
                    visibleRemoteRaw = rawResult
                    Log.i(TAG, "RL remote published lkCatchupMs=${flow?.lastCatchupMs} expired=${flow?.expiredResponses}")
                }
                inferenceError = null
                modelReady = true
                lastInferenceTimeMillis = endToEndMs
                updateLiveFps(SystemClock.elapsedRealtime())
                frameResults.add(frameResult)
                frameCounter = frameResults.size
                if (frameCounter == 1 || frameCounter % LOG_EVERY_FRAMES == 0) {
                    Log.i(
                        TAG,
                        "frame=$frameId, segment=REMOTE, e2e=${endToEndMs}ms, " +
                            "rtt=${remoteResult.metrics.roundTripMs}ms, " +
                            "server=${remoteResult.metrics.totalServerMs}ms, " +
                            "inference=${remoteResult.metrics.inferenceMs}ms, " +
                            "uplink=${remoteResult.metrics.encodedBytes}B"
                    )
                }
            } catch (exception: Exception) {
                recordFailure(attempt, exception, "REMOTE_REQUEST")
                if (generation == acquisitionGeneration) {
                    detectionResult = null
                    inferenceError = "Remote inference failed: ${exception.message ?: exception.javaClass.simpleName}"
                }
                Log.e(TAG, "Remote inference failed", exception)
            } finally {
                if (generation == acquisitionGeneration) {
                    remoteRequestInFlight.set(false)
                    adaptiveController?.remoteFinished()
                }
            }
        }
    }

    private fun recordFailure(attempt: FrameAttempt, exception: Exception, stage: String) {
        val remote = exception as? RemoteRequestException
        val timeout = generateSequence<Throwable>(exception) { it.cause }.any { it is SocketTimeoutException }
        val failure = FrameFailure(
            stage = remote?.stage ?: stage,
            code = if (timeout) "SOCKET_TIMEOUT" else remote?.code ?: "${stage}_ERROR",
            message = (exception.message ?: exception.javaClass.simpleName).take(512),
            exceptionType = (exception.cause ?: exception).javaClass.name,
            httpStatus = remote?.httpStatus
        )
        val accepted = completeAttemptAndJournal(attempt, attempt.failed(
            if (timeout) FrameOutcome.TIMEOUT else FrameOutcome.ERROR,
            failure, System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos()
        ))
        if (accepted) viewModelScope.launch {
            if (attempt.session == acquisitionGeneration) failedFrameCounter++
        }
        if (accepted && attempt.session == acquisitionGeneration) {
            qualityState.noteFailure(if (timeout) FrameOutcome.TIMEOUT else FrameOutcome.ERROR)
        }
    }

    private fun completeAttemptAndJournal(attempt: FrameAttempt, result: FrameResult): Boolean =
        synchronized(acquisitionManager) {
            acquisitionManager.completeAttempt(attempt, result).also { accepted ->
                if (accepted) storageManager.appendRecoveryRecord(result)
            }
        }

    private fun updateLiveFps(nowMillis: Long) {
        recentFrameTimes.addLast(nowMillis)
        while (recentFrameTimes.isNotEmpty() && nowMillis - recentFrameTimes.first > FPS_WINDOW_MILLIS) {
            recentFrameTimes.removeFirst()
        }
        processingFps = recentFrameTimes.size * 1000f / FPS_WINDOW_MILLIS
    }

    override fun onCleared() {
        preparationJob?.cancel()
        autoStopJob?.cancel()
        frameProcessor.close()
        super.onCleared()
    }

    private companion object {
        const val REMOTE_MODEL_SHA256 = "1d2aa9e26452c7413c279a018f050ef291f42b8d67dd60defc48161dc9a8b540"
        const val POLICY_CHECKPOINT_SHA256 = "802216ee8a4973720cd880e79a33eeb13627cac2db3a12909c65a1412495b130"
        const val POLICY_NORMALIZER_SHA256 = "aba0cd6e6576aae499921f0edbe6cbca117cb1a87153eb3378e5ea85eab7080b"
        const val FPS_WINDOW_MILLIS = 2_000L
        const val LOG_EVERY_FRAMES = 10
        const val TAG = "PPE-Inference"
    }
}
