package it.polito.ppemobile.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import it.polito.ppemobile.models.AcquisitionConfig
import it.polito.ppemobile.inference.LocalModelCatalog
import it.polito.ppemobile.models.enums.CVModel
import it.polito.ppemobile.models.enums.OffloadingStrategy
import it.polito.ppemobile.models.enums.PPEType

import it.polito.ppemobile.models.enums.Runtime
import it.polito.ppemobile.models.enums.LocalAcceleration
import it.polito.ppemobile.models.enums.LocalQuantization
import it.polito.ppemobile.ui.formatters.displayName
import it.polito.ppemobile.ui.formatters.supportingText
import it.polito.ppemobile.ui.components.ModelMetricsDialog
import it.polito.ppemobile.remote.RemoteInferenceClient
import it.polito.ppemobile.remote.RemoteServerStatus
import it.polito.ppemobile.storage.AppSettingsStore
import it.polito.ppemobile.storage.RemoteServerSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

private const val FROZEN_REMOTE_SHA256 = "1d2aa9e26452c7413c279a018f050ef291f42b8d67dd60defc48161dc9a8b540"

@Composable
fun AcquisitionConfigurationScreen(
    initialConfiguration: AcquisitionConfig,
    onStartAcquisitionClick: (AcquisitionConfig) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val serverStore = remember { AppSettingsStore(context.applicationContext) }
    var endpointRefresh by remember { mutableIntStateOf(0) }
    var endpointsChecking by remember { mutableStateOf(true) }
    var remoteEndpoints by remember { mutableStateOf<List<RemoteEndpointOption>>(emptyList()) }
    var selectedRemote by remember { mutableStateOf<RemoteEndpointOption?>(null) }
    var endpointMessage by remember { mutableStateOf("Checking saved remote endpoints...") }
    LaunchedEffect(endpointRefresh) {
        endpointsChecking = true
        val results = coroutineScope {
            serverStore.loadRemoteServers().map { endpoint ->
                async(Dispatchers.IO) {
                    runCatching { endpoint to RemoteInferenceClient(endpoint.baseUrl).status() }.getOrNull()
                }
            }.awaitAll()
        }
        remoteEndpoints = results.mapNotNull { result ->
            val (endpoint, status) = result ?: return@mapNotNull null
            if (status.ready && status.apiVersion == "1.0" && status.modelSha256 != null) {
                RemoteEndpointOption(endpoint, status)
            } else null
        }
        selectedRemote = remoteEndpoints.firstOrNull { endpoint ->
            endpoint.settings.host == initialConfiguration.remoteHost &&
                endpoint.settings.port == initialConfiguration.remotePort &&
                endpoint.status.modelId == initialConfiguration.remoteModelId &&
                endpoint.status.modelSha256 == initialConfiguration.remoteModelSha256
        } ?: remoteEndpoints.firstOrNull()
        endpointMessage = if (remoteEndpoints.isEmpty()) {
            "No ready model with a checkpoint hash. Check Settings, VPN and server version."
        } else "${remoteEndpoints.size} remote model endpoint(s) ready."
        endpointsChecking = false
    }
    val serverReady = remoteEndpoints.isNotEmpty()
    var selectedModel by remember(initialConfiguration) { mutableStateOf(baseLocalModel(initialConfiguration.cvModel)) }
    var selectedQuantization by remember(initialConfiguration) {
        mutableStateOf(
            when {
                initialConfiguration.cvModel in STATIC_PER_TENSOR_MODELS -> LocalQuantization.W8A8_STATIC
                initialConfiguration.cvModel in DYNAMIC_W8A32_MODELS -> LocalQuantization.W8A32_DYNAMIC
                initialConfiguration.localQuantization == LocalQuantization.W8A32_DYNAMIC -> LocalQuantization.W8A32_DYNAMIC
                initialConfiguration.localQuantization == LocalQuantization.FP16_GPU &&
                    initialConfiguration.localAcceleration == LocalAcceleration.GPU -> LocalQuantization.FP16_GPU
                else -> LocalQuantization.FP32
            }
        )
    }
    var selectedAcceleration by remember(initialConfiguration) { mutableStateOf(initialConfiguration.localAcceleration) }
    var selectedStrategy by remember(initialConfiguration) {
        mutableStateOf(initialConfiguration.offloadingStrategy)
    }
    var selectedQuality by remember(initialConfiguration) {
        mutableStateOf(initialConfiguration.videoQuality)
    }
    var selectedFps by remember(initialConfiguration) {
        mutableIntStateOf(initialConfiguration.fps)
    }
    var selectedCompression by remember(initialConfiguration) {
        mutableIntStateOf(initialConfiguration.compressionLevel)
    }
    var lucasKanadeEnabled by remember(initialConfiguration) {
        mutableStateOf(initialConfiguration.lucasKanadeEnabled)
    }
    // Deliberately not restored from a previous run: each off-protocol adaptive test
    // requires a fresh, explicit choice on this screen.
    var exploratoryAdaptiveEnabled by remember { mutableStateOf(false) }
    var selectedCountdown by remember(initialConfiguration) {
        mutableIntStateOf(initialConfiguration.countdownSeconds)
    }
    var selectedDuration by remember(initialConfiguration) {
        mutableStateOf(initialConfiguration.durationSeconds)
    }
    var selectedPPEs by remember(initialConfiguration) {
        mutableStateOf(initialConfiguration.selectedPPEs.toSet())
    }
    var metricsModel by remember { mutableStateOf<CVModel?>(null) }
    val officialAdaptiveConfiguration = selectedModel == CVModel.YOLO26N_V2 &&
        selectedAcceleration == LocalAcceleration.NPU &&
        selectedQuantization == LocalQuantization.FP32 &&
        selectedFps == 30 && selectedQuality == "720p" && selectedCompression == 80 &&
        selectedPPEs == setOf(PPEType.HELMET, PPEType.SAFETY_VEST, PPEType.GLOVES) &&
        selectedRemote?.status?.modelId == "yolo26n-ppe-v2-960" &&
        selectedRemote?.status?.modelSha256.equals(FROZEN_REMOTE_SHA256, ignoreCase = true)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
    ) {
        Text(
            text = "Acquisition Configuration",
            style = MaterialTheme.typography.headlineMedium
        )

        Spacer(modifier = Modifier.height(24.dp))

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Configuration",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "PPE to detect",
                    style = MaterialTheme.typography.labelLarge
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    PPE_SELECTION_OPTIONS.forEach { option ->
                        FilterChip(
                            selected = option.type in selectedPPEs,
                            onClick = {
                                selectedPPEs = if (option.type in selectedPPEs) {
                                    if (selectedPPEs.size > 1) selectedPPEs - option.type
                                    else selectedPPEs
                                } else {
                                    selectedPPEs + option.type
                                }
                            },
                            label = { Text(option.label) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Text(
                    text = "Only the selected PPE classes are displayed, recorded and requested from the remote service. At least one class must remain active.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(10.dp))

                ConfigDropdown(
                    label = "Execution strategy",
                    selectedLabel = when (selectedStrategy) {
                        OffloadingStrategy.ALWAYS_LOCAL -> "Always local"
                        OffloadingStrategy.ALWAYS_OFFLOAD -> "Always offload"
                        else -> "Adaptive offloading"
                    },
                    options = listOf(
                        ConfigOption(OffloadingStrategy.ALWAYS_LOCAL, "Always local"),
                        ConfigOption(OffloadingStrategy.ALWAYS_OFFLOAD, "Always offload"),
                        ConfigOption(OffloadingStrategy.REINFORCEMENT_LEARNING, "Adaptive offloading")
                    ),
                    supportingText = if (serverReady) endpointMessage else "Remote execution requires a ready endpoint. Configure it in Settings and activate the VPN.",
                    onValueSelected = {
                        selectedStrategy = it
                        if (it == OffloadingStrategy.REINFORCEMENT_LEARNING) {
                            exploratoryAdaptiveEnabled = false
                            selectedModel = CVModel.YOLO26N_V2
                            selectedAcceleration = LocalAcceleration.NPU
                            selectedQuantization = LocalQuantization.FP32
                            selectedFps = 30
                            selectedQuality = "720p"
                            selectedCompression = 80
                            selectedPPEs = setOf(PPEType.HELMET, PPEType.SAFETY_VEST, PPEType.GLOVES)
                            selectedRemote = remoteEndpoints.firstOrNull { endpoint ->
                                endpoint.status.modelId == "yolo26n-ppe-v2-960" &&
                                    endpoint.status.modelSha256.equals(FROZEN_REMOTE_SHA256, ignoreCase = true)
                            }
                            lucasKanadeEnabled = true
                        }
                        if (it == OffloadingStrategy.ALWAYS_OFFLOAD) lucasKanadeEnabled = true
                    }
                )

                if (selectedStrategy == OffloadingStrategy.REINFORCEMENT_LEARNING) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = exploratoryAdaptiveEnabled,
                            onCheckedChange = { exploratoryAdaptiveEnabled = it }
                        )
                        Text("Exploratory adaptive configuration")
                    }
                    Text(
                        if (exploratoryAdaptiveEnabled)
                            "Allows other FPS, models and acquisition settings for pilot checks. " +
                                "The policy was trained for the 30 FPS / YOLO26n 640 NPU + 960 remote setup; " +
                                "these runs are not directly comparable with the official protocol."
                        else
                            "Official adaptive preset: 30 FPS, 720p, JPEG 80, YOLO26n 640 FP32/NPU " +
                                "and the frozen YOLO26n 960 remote model. Tick this box only for exploratory runs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (selectedStrategy != OffloadingStrategy.ALWAYS_OFFLOAD) {
                    ConfigDropdown(
                        label = "Local accelerator",
                        selectedLabel = if (selectedQuantization == LocalQuantization.W8A32_DYNAMIC)
                            selectedAcceleration.w8a32Label() else selectedAcceleration.label,
                        options = LocalAcceleration.entries.map {
                            ConfigOption(it, if (selectedQuantization == LocalQuantization.W8A32_DYNAMIC)
                                it.w8a32Label() else it.label)
                        },
                        supportingText = if (selectedQuantization == LocalQuantization.W8A32_DYNAMIC)
                            "CPU uses per-channel weights. GPU/NPU use per-tensor weights; Auto tries NPU then GPU. No CPU fallback."
                            else "Auto tries NPU, GPU, then CPU. Any fallback is recorded in JSONL.",
                        onValueSelected = {
                            selectedAcceleration = it
                            if (it != LocalAcceleration.GPU && selectedQuantization == LocalQuantization.FP16_GPU) {
                                selectedQuantization = LocalQuantization.FP32
                            }
                        }
                    )
                    ConfigDropdown(
                        label = "Local model",
                        selectedLabel = selectedModel.displayName(),
                        options = BASE_LOCAL_MODELS.map { model ->
                            ConfigOption(model, model.displayName())
                        },
                        supportingText = "Choose the model family and resolution; quantization is selected separately.",
                        onInfoClick = { metricsModel = LocalModelCatalog.resolve(selectedModel, selectedQuantization, selectedAcceleration) },
                        onValueSelected = { selectedModel = it }
                    )
                    Text("Local quantization", style = MaterialTheme.typography.labelLarge)
                    listOf(
                        listOf(LocalQuantization.FP32 to "FP32", LocalQuantization.FP16_GPU to "FP16"),
                        listOf(LocalQuantization.W8A32_DYNAMIC to "W8A32", LocalQuantization.W8A8_STATIC to "W8A8 static")
                    ).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            row.forEach { (quantization, label) ->
                                FilterChip(
                                    selected = selectedQuantization == quantization,
                                    onClick = { selectedQuantization = quantization },
                                    enabled = when (quantization) {
                                        LocalQuantization.FP16_GPU -> selectedAcceleration == LocalAcceleration.GPU
                                        LocalQuantization.W8A32_DYNAMIC -> true
                                        else -> true
                                    },
                                    label = { Text(label) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                    Text(
                        "FP16 reuses FP32 weights with GPU FP16 compute. W8A32 selects a per-channel CPU or per-tensor GPU/NPU artifact; the exact SHA-256 is exported. W8A32 GPU/NPU never falls back to CPU. W8A8 uses per-tensor PTQ.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (selectedStrategy != OffloadingStrategy.ALWAYS_LOCAL) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = lucasKanadeEnabled,
                            onCheckedChange = { lucasKanadeEnabled = it })
                        Text("Lucas–Kanade tracking (default on)")
                    }
                    Text("Enable remote-box motion compensation; this choice is saved with the experiment.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ConfigDropdown(
                        label = "Remote model",
                        selectedLabel = selectedRemote?.let { "${it.status.modelId} · ${it.status.inputSize}" } ?: "No model available",
                        options = remoteEndpoints.map { endpoint ->
                            ConfigOption(endpoint, "${endpoint.status.modelId} · ${endpoint.status.inputSize} · ${endpoint.settings.host}:${endpoint.settings.port}")
                        },
                        supportingText = selectedRemote?.let { endpoint ->
                            "SHA-256 ${endpoint.status.modelSha256?.take(16)}… · ${endpoint.status.gpuName ?: endpoint.status.device}"
                        } ?: endpointMessage,
                        fieldEnabled = serverReady && !endpointsChecking,
                        onValueSelected = { selectedRemote = it }
                    )
                    Button(onClick = { endpointRefresh++ }) { Text("Refresh remote models") }
                }

                ConfigDropdown(
                    label = "Analysis Resolution",
                    selectedLabel = selectedQuality,
                    options = listOf(
                        ConfigOption("720p", "720p"),
                        ConfigOption("1080p", "1080p"),
                        ConfigOption("4K", "4K", false, "Disabled for the current FP32 baseline")
                    ),
                    supportingText = "Requested from CameraX; the closest supported resolution may be selected by the device.",
                    onValueSelected = { selectedQuality = it }
                )

                ConfigDropdown(
                    label = "Maximum Analysis FPS",
                    selectedLabel = "$selectedFps FPS",
                    options = listOf(
                        ConfigOption(15, "15 FPS"),
                        ConfigOption(30, "30 FPS"),
                        ConfigOption(60, "60 FPS")
                    ),
                    supportingText = "Upper bound only; actual FPS is limited by inference latency.",
                    onValueSelected = { selectedFps = it }
                )

                ConfigDropdown<Int>(
                    label = "JPEG Compression",
                    selectedLabel = "JPEG $selectedCompression",
                    options = listOf(60, 70, 80, 90).map { ConfigOption(it, "JPEG $it") },
                    supportingText = if (selectedStrategy == OffloadingStrategy.ALWAYS_OFFLOAD) {
                        "Controls uplink payload size and image quality for remote inference."
                    } else {
                        "Not applied to local inference."
                    },
                    onValueSelected = { selectedCompression = it }
                )

                Spacer(modifier = Modifier.height(10.dp))
                Text("Experiment timing", style = MaterialTheme.typography.titleSmall)
                ConfigDropdown(
                    label = "Start countdown",
                    selectedLabel = if (selectedCountdown == 0) "None" else "$selectedCountdown s",
                    options = listOf(0, 5, 10, 15, 30, 60, 120).map { seconds ->
                        ConfigOption(seconds, if (seconds == 0) "None" else "$seconds s")
                    },
                    supportingText = "The camera preview stays visible; no experiment frames are admitted until the countdown and model warm-up finish.",
                    onValueSelected = { selectedCountdown = it }
                )
                ConfigDropdown<Int?>(
                    label = "Acquisition duration",
                    selectedLabel = selectedDuration?.let { "${it / 60} min" } ?: "Manual stop",
                    options = listOf<Int?>(null, 60, 120, 180, 300, 600, 900, 1200, 1800).map { seconds ->
                        ConfigOption(seconds, seconds?.let { "${it / 60} min" } ?: "Manual stop")
                    },
                    supportingText = "Measured from actual session start with Android's monotonic clock. Stop can end a session early.",
                    onValueSelected = { selectedDuration = it }
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = {
                onStartAcquisitionClick(
                    initialConfiguration.copy(
                        offloadingStrategy = selectedStrategy,
                        cvModel = LocalModelCatalog.resolve(selectedModel, selectedQuantization, selectedAcceleration),
                        runtime = if (selectedStrategy == OffloadingStrategy.ALWAYS_OFFLOAD) Runtime.REMOTE_SERVER else Runtime.TFLITE,
                        localAcceleration = selectedAcceleration,
                        localQuantization = selectedQuantization,
                        fps = selectedFps,
                        videoQuality = selectedQuality,
                        compressionLevel = selectedCompression,
                        countdownSeconds = selectedCountdown,
                        durationSeconds = selectedDuration,
                        remoteHost = if (selectedStrategy != OffloadingStrategy.ALWAYS_LOCAL) selectedRemote?.settings?.host else null,
                        remotePort = if (selectedStrategy != OffloadingStrategy.ALWAYS_LOCAL) selectedRemote?.settings?.port else null,
                        remoteModelId = if (selectedStrategy != OffloadingStrategy.ALWAYS_LOCAL) selectedRemote?.status?.modelId else null,
                        remoteModelVersion = if (selectedStrategy != OffloadingStrategy.ALWAYS_LOCAL) selectedRemote?.status?.modelVersion else null,
                        remoteModelSha256 = if (selectedStrategy != OffloadingStrategy.ALWAYS_LOCAL) selectedRemote?.status?.modelSha256 else null,
                        lucasKanadeEnabled = selectedStrategy != OffloadingStrategy.ALWAYS_LOCAL && lucasKanadeEnabled,
                        adaptiveExploratory = selectedStrategy == OffloadingStrategy.REINFORCEMENT_LEARNING && exploratoryAdaptiveEnabled,
                        selectedPPEs = PPE_SELECTION_OPTIONS
                            .map { it.type }
                            .filter { it in selectedPPEs }
                    )
                )
            },
            enabled = selectedStrategy == OffloadingStrategy.ALWAYS_LOCAL ||
                (selectedStrategy != OffloadingStrategy.ALWAYS_LOCAL && serverReady && selectedRemote != null &&
                    (selectedStrategy != OffloadingStrategy.REINFORCEMENT_LEARNING ||
                        exploratoryAdaptiveEnabled || officialAdaptiveConfiguration)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Continue to camera")
        }
    }

    metricsModel?.let { model ->
        ModelMetricsDialog(
            model = model,
            onDismissRequest = { metricsModel = null }
        )
    }
}

private data class RemoteEndpointOption(
    val settings: RemoteServerSettings,
    val status: RemoteServerStatus
)

private data class PpeSelectionOption(
    val type: PPEType,
    val label: String
)

private val PPE_SELECTION_OPTIONS = listOf(
    PpeSelectionOption(PPEType.HELMET, "Helmet"),
    PpeSelectionOption(PPEType.SAFETY_VEST, "Vest"),
    PpeSelectionOption(PPEType.GLOVES, "Gloves"),
    PpeSelectionOption(PPEType.BOOTS, "Boots")
)

private val BASE_LOCAL_MODELS = listOf(CVModel.YOLO26N_V2, CVModel.YOLO11N_V2, CVModel.YOLO26N_V2_960)
private val STATIC_PER_TENSOR_MODELS = setOf(
    CVModel.YOLO26N_V2_640_W8A8_PER_TENSOR,
    CVModel.YOLO11N_V2_640_W8A8_PER_TENSOR,
    CVModel.YOLO26N_V2_960_W8A8_PER_TENSOR
)
private val DYNAMIC_W8A32_MODELS = setOf(
    CVModel.YOLO26N_V2_640_W8A32_DYNAMIC,
    CVModel.YOLO11N_V2_640_W8A32_PER_CHANNEL,
    CVModel.YOLO26N_V2_960_W8A32_PER_CHANNEL,
    CVModel.YOLO26N_V2_640_W8A32_PER_TENSOR,
    CVModel.YOLO11N_V2_640_W8A32_PER_TENSOR,
    CVModel.YOLO26N_V2_960_W8A32_PER_TENSOR
)

private fun baseLocalModel(model: CVModel): CVModel = when (model) {
    CVModel.YOLO11N_V2_640_W8A8_PER_TENSOR,
    CVModel.YOLO11N_V2_640_W8A32_PER_CHANNEL,
    CVModel.YOLO11N_V2_640_W8A32_PER_TENSOR -> CVModel.YOLO11N_V2
    CVModel.YOLO26N_V2_960_W8A8_PER_TENSOR -> CVModel.YOLO26N_V2_960
    CVModel.YOLO26N_V2_640_W8A8_PER_TENSOR,
    CVModel.YOLO26N_V2_640_W8A32_DYNAMIC,
    CVModel.YOLO26N_V2_640_W8A32_PER_TENSOR,
    CVModel.YOLO26N_V2_640_W8A8_STATIC -> CVModel.YOLO26N_V2
    CVModel.YOLO26N_V2_960_W8A32_PER_CHANNEL,
    CVModel.YOLO26N_V2_960_W8A32_PER_TENSOR -> CVModel.YOLO26N_V2_960
    else -> model.takeIf { it in BASE_LOCAL_MODELS } ?: CVModel.YOLO26N_V2
}

private fun LocalAcceleration.w8a32Label(): String = when (this) {
    LocalAcceleration.CPU -> "CPU · per-channel"
    LocalAcceleration.GPU -> "GPU · per-tensor (no CPU fallback)"
    LocalAcceleration.NPU -> "NPU · per-tensor (no CPU fallback)"
    LocalAcceleration.AUTO -> "Auto · NPU then GPU (no CPU fallback)"
}

private data class ConfigOption<T>(
    val value: T,
    val label: String,
    val enabled: Boolean = true,
    val unavailableReason: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ConfigDropdown(
    label: String,
    selectedLabel: String,
    options: List<ConfigOption<T>>,
    onValueSelected: (T) -> Unit,
    supportingText: String? = null,
    fieldEnabled: Boolean = true,
    onInfoClick: (() -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = label, style = MaterialTheme.typography.labelLarge)
            onInfoClick?.let { showInfo ->
                IconButton(
                    onClick = showInfo,
                    modifier = Modifier.semantics {
                        contentDescription = "$label information"
                    }
                ) {
                    Text(
                        text = "ⓘ",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = {
                if (fieldEnabled) expanded = !expanded
            }
        ) {
            OutlinedTextField(
                value = selectedLabel,
                onValueChange = {},
                readOnly = true,
                enabled = fieldEnabled,
                modifier = Modifier
                    .menuAnchor(
                        type = ExposedDropdownMenuAnchorType.PrimaryNotEditable,
                        enabled = fieldEnabled
                    )
                    .fillMaxWidth(),
                trailingIcon = {
                    if (fieldEnabled) {
                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                    }
                }
            )

            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(option.label)
                                option.unavailableReason?.let { reason ->
                                    Text(
                                        text = reason,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        },
                        enabled = option.enabled,
                        onClick = {
                            onValueSelected(option.value)
                            expanded = false
                        }
                    )
                }
            }
        }

        supportingText?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 3.dp)
            )
        }
    }
}
