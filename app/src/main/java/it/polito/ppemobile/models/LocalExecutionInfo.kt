package it.polito.ppemobile.models

data class LocalExecutionInfo(
    val requested: String,
    val configuredBackend: String,
    val runtimeApi: String,
    val fallbackReason: String?,
    val warmUpMs: Double,
    val soc: String,
    val gpuRenderer: String,
    val runtimeAccelerators: List<String>,
    /** Explicit LiteRT GPU precision option, or null when the GPU is not active. */
    val gpuPrecisionConfigured: String? = null,
    val modelSha256: String? = null,
    val modelAssetPath: String? = null,
    val modelPrecisionLabel: String? = null,
    // LiteRT CompiledModel does not expose per-operator placement in the Kotlin API.
    val acceleratorPlacementVerified: Boolean = false
)
