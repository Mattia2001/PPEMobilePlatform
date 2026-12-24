package it.polito.ppemobile.inference

import it.polito.ppemobile.models.enums.CVModel
import it.polito.ppemobile.models.enums.LocalAcceleration
import it.polito.ppemobile.models.enums.LocalQuantization
import it.polito.ppemobile.models.enums.PPEType

data class LocalModelDefinition(
    val model: CVModel,
    val assetPath: String,
    val metadataAssetPath: String,
    val datasetLabel: String,
    val inputSize: Int,
    val outputCandidates: Int,
    val classNames: List<String>,
    val ppeTypesByClassId: Map<Int, PPEType>,
    val evaluation: ModelEvaluationSummary,
    val precisionLabel: String,
    val artifactSha256: String,
    val evaluationAvailable: Boolean = true
)

data class PerClassMetric(
    val className: String,
    val map50To95: Double
)

data class ModelEvaluationSummary(
    val testSetLabel: String,
    val images: Int,
    val annotations: Int,
    val precision: Double,
    val recall: Double,
    val map50: Double,
    val map50To95: Double,
    val perClass: List<PerClassMetric>
)

/** Single source of truth for models that are bundled and executable on the device. */
object LocalModelCatalog {
    private val v2ClassNames = listOf(
        "person", "helmet", "safety_vest", "gloves", "safety_boots"
    )
    private val v2PpeTypes = mapOf(
        1 to PPEType.HELMET,
        2 to PPEType.SAFETY_VEST,
        3 to PPEType.GLOVES,
        4 to PPEType.BOOTS
    )

    private val definitions = linkedMapOf(
        CVModel.YOLO26N_V2 to LocalModelDefinition(
            model = CVModel.YOLO26N_V2,
            assetPath = "models/yolo26n_sh17_pictor_construction_v2_best_fp32.tflite",
            metadataAssetPath = "models/yolo26n_sh17_pictor_construction_v2_best_fp32.json",
            datasetLabel = "SH17 + Pictor-PPE + Construction-PPE (v2)",
            inputSize = 640,
            outputCandidates = 8400,
            classNames = v2ClassNames,
            ppeTypesByClassId = v2PpeTypes,
            precisionLabel = "FP32",
            artifactSha256 = "a6dbc77ae77382c9cf2d96c4269a063fd5e4537f5f97f2d2d9db85867fa2a571",
            evaluation = ModelEvaluationSummary(
                testSetLabel = "Unified PPE v2 test",
                images = 1107,
                annotations = 3446,
                precision = 0.850233,
                recall = 0.697558,
                map50 = 0.761983,
                map50To95 = 0.465851,
                perClass = listOf(
                    PerClassMetric("person", 0.654613),
                    PerClassMetric("helmet", 0.430808),
                    PerClassMetric("safety vest", 0.525664),
                    PerClassMetric("gloves", 0.331322),
                    PerClassMetric("safety boots", 0.386846)
                )
            )
        ),
        CVModel.YOLO11N_V2 to LocalModelDefinition(
            model = CVModel.YOLO11N_V2,
            assetPath = "models/yolo11n_sh17_pictor_construction_v2_640_best_fp32.tflite",
            metadataAssetPath = "models/yolo11n_sh17_pictor_construction_v2_640_best_fp32.json",
            datasetLabel = "SH17 + Pictor-PPE + Construction-PPE (v2)",
            inputSize = 640,
            outputCandidates = 8400,
            classNames = v2ClassNames,
            ppeTypesByClassId = v2PpeTypes,
            precisionLabel = "FP32",
            artifactSha256 = "4fb1b9657531f061e2b979ba5bada6d419f274b036e4036310ab6af3d63abc1c",
            evaluation = ModelEvaluationSummary(
                testSetLabel = "Frozen unified PPE v2 test",
                images = 1107,
                annotations = 3446,
                precision = 0.844785,
                recall = 0.668930,
                map50 = 0.752135,
                map50To95 = 0.457847,
                perClass = listOf(
                    PerClassMetric("person", 0.642734),
                    PerClassMetric("helmet", 0.419878),
                    PerClassMetric("safety vest", 0.533917),
                    PerClassMetric("gloves", 0.306665),
                    PerClassMetric("safety boots", 0.386039)
                )
            )
        ),
        CVModel.YOLO26N_V2_960 to LocalModelDefinition(
            model = CVModel.YOLO26N_V2_960,
            assetPath = "models/yolo26n_sh17_pictor_construction_v2_960_best_fp32.tflite",
            metadataAssetPath = "models/yolo26n_sh17_pictor_construction_v2_960_best_fp32.json",
            datasetLabel = "SH17 + Pictor-PPE + Construction-PPE (v2)",
            inputSize = 960,
            outputCandidates = 18900,
            classNames = v2ClassNames,
            ppeTypesByClassId = v2PpeTypes,
            precisionLabel = "FP32",
            artifactSha256 = "e3effdc76809899435f8add56d3da992f539e6d50520c1ab86abd89a3dffabdb",
            evaluation = ModelEvaluationSummary(
                testSetLabel = "Frozen unified PPE v2 test",
                images = 1107,
                annotations = 3446,
                precision = 0.862672,
                recall = 0.724169,
                map50 = 0.798944,
                map50To95 = 0.494422,
                perClass = listOf(
                    PerClassMetric("person", 0.671464),
                    PerClassMetric("helmet", 0.490715),
                    PerClassMetric("safety vest", 0.541713),
                    PerClassMetric("gloves", 0.376033),
                    PerClassMetric("safety boots", 0.392187)
                )
            )
        )
    ).apply {
        val fp32 = getValue(CVModel.YOLO26N_V2)
        put(CVModel.YOLO26N_V2_640_W8A8_PER_TENSOR, fp32.copy(
            model = CVModel.YOLO26N_V2_640_W8A8_PER_TENSOR,
            assetPath = "models/experimental/yolo26n_640_w8a8_per_tensor.tflite",
            metadataAssetPath = "models/experimental/yolo26n_640_w8a8_per_tensor.json",
            precisionLabel = "W8A8 static PTQ per-tensor",
            artifactSha256 = "cdada3ef4671b91320eedae8e683bf17aa5691fa0d02300ee24e8320a67f74f3",
            evaluation = ModelEvaluationSummary("Frozen unified PPE v2 test", 1107, 3446, 0.789330, 0.634579, 0.630510, 0.331976,
                listOf(PerClassMetric("person", 0.485530), PerClassMetric("helmet", 0.235326), PerClassMetric("safety vest", 0.451190), PerClassMetric("gloves", 0.206051), PerClassMetric("safety boots", 0.281784)))
        ))
        put(CVModel.YOLO11N_V2_640_W8A8_PER_TENSOR, getValue(CVModel.YOLO11N_V2).copy(
            model = CVModel.YOLO11N_V2_640_W8A8_PER_TENSOR,
            assetPath = "models/experimental/yolo11n_640_w8a8_per_tensor.tflite",
            metadataAssetPath = "models/experimental/yolo11n_640_w8a8_per_tensor.json",
            precisionLabel = "W8A8 static PTQ per-tensor",
            artifactSha256 = "4efeeaa08287e176b651190f625218be9adfd338b0ee81a9e1d5596e819bee2c",
            evaluation = ModelEvaluationSummary("Frozen unified PPE v2 test", 1107, 3446, 0.814020, 0.618181, 0.649489, 0.341280,
                listOf(PerClassMetric("person", 0.506934), PerClassMetric("helmet", 0.243446), PerClassMetric("safety vest", 0.458918), PerClassMetric("gloves", 0.200307), PerClassMetric("safety boots", 0.296794)))
        ))
        put(CVModel.YOLO26N_V2_960_W8A8_PER_TENSOR, getValue(CVModel.YOLO26N_V2_960).copy(
            model = CVModel.YOLO26N_V2_960_W8A8_PER_TENSOR,
            assetPath = "models/experimental/yolo26n_960_w8a8_per_tensor.tflite",
            metadataAssetPath = "models/experimental/yolo26n_960_w8a8_per_tensor.json",
            precisionLabel = "W8A8 static PTQ per-tensor",
            artifactSha256 = "931a666bb6e53bc61c1a97d37a3f30957ccb741a5c11cb2bf247afdafcfdf808",
            evaluation = ModelEvaluationSummary("Frozen unified PPE v2 test", 1107, 3446, 0.737617, 0.688341, 0.652999, 0.334190,
                listOf(PerClassMetric("person", 0.507571), PerClassMetric("helmet", 0.214184), PerClassMetric("safety vest", 0.449988), PerClassMetric("gloves", 0.209047), PerClassMetric("safety boots", 0.290160)))
        ))
        put(
            CVModel.YOLO26N_V2_640_W8A32_DYNAMIC,
            fp32.copy(
                model = CVModel.YOLO26N_V2_640_W8A32_DYNAMIC,
                assetPath = "models/experimental/yolo26n_640_w8a32_dynamic.tflite",
                metadataAssetPath = "models/experimental/yolo26n_640_w8a32_dynamic.json",
                precisionLabel = "W8A32 dynamic PTQ per-channel",
                artifactSha256 = "e2e2680dda90940135244afa76d946b39510d96efc3241d7860ef66380483b67",
                evaluation = ModelEvaluationSummary(
                    testSetLabel = "PTQ screening · frozen PPE v2 test",
                    images = 1107,
                    annotations = 3446,
                    precision = 0.863503,
                    recall = 0.682991,
                    map50 = 0.759279,
                    map50To95 = 0.460129,
                    perClass = listOf(
                        PerClassMetric("person", 0.646220),
                        PerClassMetric("helmet", 0.432802),
                        PerClassMetric("safety vest", 0.517894),
                        PerClassMetric("gloves", 0.320398),
                        PerClassMetric("safety boots", 0.383333)
                    )
                )
            )
        )
        put(CVModel.YOLO11N_V2_640_W8A32_PER_CHANNEL, getValue(CVModel.YOLO11N_V2).copy(
            model = CVModel.YOLO11N_V2_640_W8A32_PER_CHANNEL,
            assetPath = "models/experimental/yolo11n_640_w8a32_per_channel.tflite",
            metadataAssetPath = "models/experimental/yolo11n_640_w8a32_per_channel.json",
            precisionLabel = "W8A32 dynamic PTQ per-channel",
            artifactSha256 = "e1dd97d862bd2308621b55beb744aeaeba9d80239b2b61ba710ae7c087a92c18",
            evaluation = ModelEvaluationSummary("Frozen unified PPE v2 test · LiteRT CPU", 1107, 3446,
                0.829003, 0.682505, 0.750984, 0.453409,
                listOf(PerClassMetric("person", 0.634467), PerClassMetric("helmet", 0.412090),
                    PerClassMetric("safety vest", 0.528697), PerClassMetric("gloves", 0.303152),
                    PerClassMetric("safety boots", 0.388637)))
        ))
        put(CVModel.YOLO26N_V2_960_W8A32_PER_CHANNEL, getValue(CVModel.YOLO26N_V2_960).copy(
            model = CVModel.YOLO26N_V2_960_W8A32_PER_CHANNEL,
            assetPath = "models/experimental/yolo26n_960_w8a32_per_channel.tflite",
            metadataAssetPath = "models/experimental/yolo26n_960_w8a32_per_channel.json",
            precisionLabel = "W8A32 dynamic PTQ per-channel",
            artifactSha256 = "47b2a72f696ebdb2253e1e27f1e3e265afd08143d9f111a114013b312cc44875",
            evaluation = ModelEvaluationSummary("Frozen unified PPE v2 test · LiteRT CPU", 1107, 3446,
                0.842415, 0.732439, 0.794989, 0.491456,
                listOf(PerClassMetric("person", 0.667908), PerClassMetric("helmet", 0.493228),
                    PerClassMetric("safety vest", 0.539304), PerClassMetric("gloves", 0.363737),
                    PerClassMetric("safety boots", 0.393102)))
        ))
        put(CVModel.YOLO26N_V2_640_W8A32_PER_TENSOR, fp32.copy(
            model = CVModel.YOLO26N_V2_640_W8A32_PER_TENSOR,
            assetPath = "models/experimental/yolo26n_640_w8a32_per_tensor.tflite",
            metadataAssetPath = "models/experimental/yolo26n_640_w8a32_per_tensor.json",
            precisionLabel = "W8A32 dynamic PTQ per-tensor (GPU/NPU only)",
            artifactSha256 = "7a88ad0db595349fbe72f78f2d71aedf23f4cd5c6bebd800b67dd8c5357f16ce",
            evaluationAvailable = false
        ))
        put(CVModel.YOLO11N_V2_640_W8A32_PER_TENSOR, getValue(CVModel.YOLO11N_V2).copy(
            model = CVModel.YOLO11N_V2_640_W8A32_PER_TENSOR,
            assetPath = "models/experimental/yolo11n_640_w8a32_per_tensor.tflite",
            metadataAssetPath = "models/experimental/yolo11n_640_w8a32_per_tensor.json",
            precisionLabel = "W8A32 dynamic PTQ per-tensor (GPU/NPU only)",
            artifactSha256 = "686d78243825a95e58b8ccb1279f1eedfef3e0bfc854e73f8baf5a78c0875041",
            evaluationAvailable = false
        ))
        put(CVModel.YOLO26N_V2_960_W8A32_PER_TENSOR, getValue(CVModel.YOLO26N_V2_960).copy(
            model = CVModel.YOLO26N_V2_960_W8A32_PER_TENSOR,
            assetPath = "models/experimental/yolo26n_960_w8a32_per_tensor.tflite",
            metadataAssetPath = "models/experimental/yolo26n_960_w8a32_per_tensor.json",
            precisionLabel = "W8A32 dynamic PTQ per-tensor (GPU/NPU only)",
            artifactSha256 = "43ae5f2f4a3b503bf375691bfd0aaa2843e97af002b9cd23802bceab7cf5cabd",
            evaluationAvailable = false
        ))
        put(
            CVModel.YOLO26N_V2_640_W8A8_STATIC,
            fp32.copy(
                model = CVModel.YOLO26N_V2_640_W8A8_STATIC,
                assetPath = "models/experimental/yolo26n_640_w8a8_static.tflite",
                metadataAssetPath = "models/experimental/yolo26n_640_w8a8_static.json",
                precisionLabel = "W8A8 static PTQ (experimental)",
                artifactSha256 = "6a4ce88c1ba746aa15500aebfd3671a978869b77fe65e3869f46e6189917549d",
                evaluation = ModelEvaluationSummary(
                    testSetLabel = "PTQ screening · frozen PPE v2 test",
                    images = 1107,
                    annotations = 3446,
                    precision = 0.765434,
                    recall = 0.656547,
                    map50 = 0.625822,
                    map50To95 = 0.325448,
                    perClass = listOf(
                        PerClassMetric("person", 0.465260),
                        PerClassMetric("helmet", 0.226386),
                        PerClassMetric("safety vest", 0.436011),
                        PerClassMetric("gloves", 0.222053),
                        PerClassMetric("safety boots", 0.277531)
                    )
                )
            )
        )
    }

    val availableModels: List<CVModel> = definitions.keys.toList()

    fun isW8a32PerTensor(model: CVModel): Boolean = model in setOf(
        CVModel.YOLO26N_V2_640_W8A32_PER_TENSOR,
        CVModel.YOLO11N_V2_640_W8A32_PER_TENSOR,
        CVModel.YOLO26N_V2_960_W8A32_PER_TENSOR
    )

    fun isW8a32PerChannel(model: CVModel): Boolean = model in setOf(
        CVModel.YOLO26N_V2_640_W8A32_DYNAMIC,
        CVModel.YOLO11N_V2_640_W8A32_PER_CHANNEL,
        CVModel.YOLO26N_V2_960_W8A32_PER_CHANNEL
    )

    fun isAvailable(model: CVModel): Boolean = model in definitions

    fun require(model: CVModel): LocalModelDefinition = definitions[model]
        ?: throw IllegalArgumentException("Model ${model.name} is not bundled in this build.")

    /** Resolve one UI quantization choice to the exact deployed artifact. */
    fun resolve(base: CVModel, quantization: LocalQuantization,
                accelerator: LocalAcceleration): CVModel = when (quantization) {
        LocalQuantization.FP32, LocalQuantization.FP16_GPU -> base
        LocalQuantization.W8A8_STATIC -> when (base) {
            CVModel.YOLO11N_V2 -> CVModel.YOLO11N_V2_640_W8A8_PER_TENSOR
            CVModel.YOLO26N_V2_960 -> CVModel.YOLO26N_V2_960_W8A8_PER_TENSOR
            CVModel.YOLO26N_V2 -> CVModel.YOLO26N_V2_640_W8A8_PER_TENSOR
            else -> error("Unsupported W8A8 base model: $base")
        }
        LocalQuantization.W8A32_DYNAMIC -> when (base) {
            CVModel.YOLO26N_V2 -> if (accelerator == LocalAcceleration.CPU)
                CVModel.YOLO26N_V2_640_W8A32_DYNAMIC else CVModel.YOLO26N_V2_640_W8A32_PER_TENSOR
            CVModel.YOLO11N_V2 -> if (accelerator == LocalAcceleration.CPU)
                CVModel.YOLO11N_V2_640_W8A32_PER_CHANNEL else CVModel.YOLO11N_V2_640_W8A32_PER_TENSOR
            CVModel.YOLO26N_V2_960 -> if (accelerator == LocalAcceleration.CPU)
                CVModel.YOLO26N_V2_960_W8A32_PER_CHANNEL else CVModel.YOLO26N_V2_960_W8A32_PER_TENSOR
            else -> error("Unsupported W8A32 base model: $base")
        }
    }
}
