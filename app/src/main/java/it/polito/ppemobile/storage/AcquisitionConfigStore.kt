package it.polito.ppemobile.storage

import android.content.Context
import it.polito.ppemobile.inference.LocalModelCatalog
import it.polito.ppemobile.models.AcquisitionConfig
import it.polito.ppemobile.models.enums.CVModel
import it.polito.ppemobile.models.enums.ExportFormat
import it.polito.ppemobile.models.enums.OffloadingStrategy
import it.polito.ppemobile.models.enums.PPEType
import it.polito.ppemobile.models.enums.Runtime
import it.polito.ppemobile.models.enums.LocalQuantization

/** Persists the most recently selected acquisition configuration. */
class AcquisitionConfigStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun load(): AcquisitionConfig {
        val defaults = AcquisitionConfig.default()
        val storedPpe = preferences.getStringSet(KEY_SELECTED_PPE, null)
            ?.mapNotNull { value -> enumValueOrNull<PPEType>(value) }
            ?.takeIf { it.isNotEmpty() }
            ?: defaults.selectedPPEs
        val migratedPpe = storedPpe
            .map { if (it == PPEType.SHOES) PPEType.BOOTS else it }
            .filter { it in SUPPORTED_PPE_TYPES }
            .distinct()
            .ifEmpty { defaults.selectedPPEs }

        val stored = AcquisitionConfig(
            offloadingStrategy = enumValueOrNull<OffloadingStrategy>(
                preferences.getString(KEY_STRATEGY, null)
            ) ?: defaults.offloadingStrategy,
            cvModel = enumValueOrNull<CVModel>(preferences.getString(KEY_MODEL, null))
                ?: defaults.cvModel,
            runtime = enumValueOrNull<Runtime>(preferences.getString(KEY_RUNTIME, null))
                ?: defaults.runtime,
            fps = preferences.getInt(KEY_FPS, defaults.fps),
            videoQuality = preferences.getString(KEY_VIDEO_QUALITY, defaults.videoQuality)
                ?: defaults.videoQuality,
            compressionLevel = preferences.getInt(KEY_COMPRESSION, defaults.compressionLevel),
            selectedPPEs = migratedPpe,
            slidingWindowEnabled = preferences.getBoolean(
                KEY_SLIDING_WINDOW,
                defaults.slidingWindowEnabled
            ),
            majorityVotingEnabled = preferences.getBoolean(
                KEY_MAJORITY_VOTING,
                defaults.majorityVotingEnabled
            ),
            localAcceleration = enumValueOrNull<it.polito.ppemobile.models.enums.LocalAcceleration>(
                preferences.getString("local_acceleration", null)
            ) ?: defaults.localAcceleration,
            localQuantization = enumValueOrNull<LocalQuantization>(
                preferences.getString("local_quantization", null)
            ) ?: defaults.localQuantization,
            exportFormat = enumValueOrNull<ExportFormat>(
                preferences.getString(KEY_EXPORT_FORMAT, null)
            ) ?: defaults.exportFormat,
            remoteHost = preferences.getString(KEY_REMOTE_HOST, null),
            remotePort = preferences.getInt(KEY_REMOTE_PORT, 0).takeIf { it in 1..65535 },
            remoteModelId = preferences.getString(KEY_REMOTE_MODEL_ID, null),
            remoteModelVersion = preferences.getString(KEY_REMOTE_MODEL_VERSION, null),
            remoteModelSha256 = preferences.getString(KEY_REMOTE_MODEL_SHA256, null),
            lucasKanadeEnabled = preferences.getBoolean(KEY_LUCAS_KANADE, defaults.lucasKanadeEnabled),
            countdownSeconds = preferences.getInt(KEY_COUNTDOWN_SECONDS, defaults.countdownSeconds).coerceIn(0, 120),
            durationSeconds = preferences.getInt(KEY_DURATION_SECONDS, defaults.durationSeconds ?: 0)
                .takeIf { it > 0 }?.coerceAtMost(7200)
        )

        val supportedLocalModel = stored.cvModel.takeIf {
            LocalModelCatalog.isAvailable(it)
        } ?: CVModel.YOLO26N_V2

        val supportedStrategy = stored.offloadingStrategy.takeIf {
            it == OffloadingStrategy.ALWAYS_LOCAL || it == OffloadingStrategy.ALWAYS_OFFLOAD ||
                it == OffloadingStrategy.REINFORCEMENT_LEARNING
        } ?: OffloadingStrategy.ALWAYS_LOCAL
        return stored.copy(
            offloadingStrategy = supportedStrategy,
            cvModel = supportedLocalModel,
            runtime = if (supportedStrategy == OffloadingStrategy.ALWAYS_OFFLOAD) {
                Runtime.REMOTE_SERVER
            } else {
                Runtime.TFLITE
            }
        )
    }

    fun save(configuration: AcquisitionConfig) {
        preferences.edit()
            .putString("local_acceleration", configuration.localAcceleration.name)
            .putString("local_quantization", configuration.localQuantization.name)
            .putString(KEY_STRATEGY, configuration.offloadingStrategy.name)
            .putString(KEY_MODEL, configuration.cvModel.name)
            .putString(KEY_RUNTIME, configuration.runtime.name)
            .putInt(KEY_FPS, configuration.fps)
            .putString(KEY_VIDEO_QUALITY, configuration.videoQuality)
            .putInt(KEY_COMPRESSION, configuration.compressionLevel)
            .putStringSet(KEY_SELECTED_PPE, configuration.selectedPPEs.map { it.name }.toSet())
            .putBoolean(KEY_SLIDING_WINDOW, configuration.slidingWindowEnabled)
            .putBoolean(KEY_MAJORITY_VOTING, configuration.majorityVotingEnabled)
            .putString(KEY_EXPORT_FORMAT, configuration.exportFormat.name)
            .putString(KEY_REMOTE_HOST, configuration.remoteHost)
            .putInt(KEY_REMOTE_PORT, configuration.remotePort ?: 0)
            .putString(KEY_REMOTE_MODEL_ID, configuration.remoteModelId)
            .putString(KEY_REMOTE_MODEL_VERSION, configuration.remoteModelVersion)
            .putString(KEY_REMOTE_MODEL_SHA256, configuration.remoteModelSha256)
            .putBoolean(KEY_LUCAS_KANADE, configuration.lucasKanadeEnabled)
            .putInt(KEY_COUNTDOWN_SECONDS, configuration.countdownSeconds)
            .putInt(KEY_DURATION_SECONDS, configuration.durationSeconds ?: 0)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumValueOrNull(value: String?): T? =
        value?.let { runCatching { enumValueOf<T>(it) }.getOrNull() }

    private companion object {
        const val PREFERENCES_NAME = "acquisition_configuration"
        const val KEY_STRATEGY = "strategy"
        const val KEY_MODEL = "model"
        const val KEY_RUNTIME = "runtime"
        const val KEY_FPS = "fps"
        const val KEY_VIDEO_QUALITY = "video_quality"
        const val KEY_COMPRESSION = "compression"
        const val KEY_SELECTED_PPE = "selected_ppe"
        const val KEY_SLIDING_WINDOW = "sliding_window"
        const val KEY_MAJORITY_VOTING = "majority_voting"
        const val KEY_EXPORT_FORMAT = "export_format"
        const val KEY_REMOTE_HOST = "remote_host"
        const val KEY_REMOTE_PORT = "remote_port"
        const val KEY_REMOTE_MODEL_ID = "remote_model_id"
        const val KEY_REMOTE_MODEL_VERSION = "remote_model_version"
        const val KEY_REMOTE_MODEL_SHA256 = "remote_model_sha256"
        const val KEY_LUCAS_KANADE = "lucas_kanade_enabled"
        const val KEY_COUNTDOWN_SECONDS = "countdown_seconds"
        const val KEY_DURATION_SECONDS = "duration_seconds"
        val SUPPORTED_PPE_TYPES = setOf(
            PPEType.HELMET,
            PPEType.SAFETY_VEST,
            PPEType.GLOVES,
            PPEType.BOOTS
        )
    }
}
