package it.polito.ppemobile

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.BuiltinNpuAcceleratorProvider
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.math.ceil

/** Diagnostic only: fixed tensor, no camera, JPEG, YOLO decoding, or UI scheduling. */
class PtqFixedInputMicrobenchmarkTest {
    private val tag = "PPE-PTQ-BENCH"
    private val baseModels = listOf(
        "fp32" to "models/yolo26n_sh17_pictor_construction_v2_best_fp32.tflite",
        "w8a32" to "models/experimental/yolo26n_640_w8a32_dynamic.tflite",
        "w8a8" to "models/experimental/yolo26n_640_w8a8_static.tflite"
    )

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun fixedTensorCpuAndNpu() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val perTensorAsset = "yolo26n_640_w8a8_per_tensor.tflite"
        val qatPerTensorAsset = "yolo26n_640_qat_per_tensor_smoke_w8a8_per_tensor.tflite"
        val qatMultiEpochAsset = "yolo26n_640_qat_multiepoch_epoch5_w8a8_per_tensor.tflite"
        val yolo11nAsset = "yolo11n_640_w8a8_per_tensor.tflite"
        val yolo26n960Asset = "yolo26n_960_w8a8_per_tensor.tflite"
        val w8a32FirstConvAsset = "w8a32_first_conv.tflite"
        val w8a32FirstConvPerTensorAsset = "w8a32_first_conv_per_tensor.tflite"
        val w8a32YoloPerTensorAsset = "yolo26n_640_w8a32_per_tensor.tflite"
        val w8a32Yolo11nPerTensorAsset = "yolo11n_640_w8a32_per_tensor.tflite"
        val w8a32Yolo26n960PerTensorAsset = "yolo26n_960_w8a32_per_tensor.tflite"
        val experimentalAssets = context.assets.list("models/experimental")?.toSet().orEmpty()
        val allModels = baseModels + (if (perTensorAsset in experimentalAssets) {
            listOf("w8a8_per_tensor" to "models/experimental/$perTensorAsset")
        } else {
            emptyList()
        }) + (if (qatPerTensorAsset in experimentalAssets) {
            listOf("qat_per_tensor_smoke" to "models/experimental/$qatPerTensorAsset")
        } else {
            emptyList()
        }) + (if (qatMultiEpochAsset in experimentalAssets) {
            listOf("qat_multiepoch_epoch5" to "models/experimental/$qatMultiEpochAsset")
        } else {
            emptyList()
        }) + (if (yolo11nAsset in experimentalAssets) {
            listOf("yolo11n_640_per_tensor" to "models/experimental/$yolo11nAsset")
        } else {
            emptyList()
        }) + (if (yolo26n960Asset in experimentalAssets) {
            listOf("yolo26n_960_per_tensor" to "models/experimental/$yolo26n960Asset")
        } else {
            emptyList()
        }) + (if (w8a32FirstConvAsset in experimentalAssets) {
            listOf("w8a32_first_conv" to "models/experimental/$w8a32FirstConvAsset")
        } else {
            emptyList()
        }) + (if (w8a32FirstConvPerTensorAsset in experimentalAssets) {
            listOf("w8a32_first_conv_per_tensor" to "models/experimental/$w8a32FirstConvPerTensorAsset")
        } else {
            emptyList()
        }) + (if (w8a32YoloPerTensorAsset in experimentalAssets) {
            listOf("w8a32_yolo_per_tensor" to "models/experimental/$w8a32YoloPerTensorAsset")
        } else {
            emptyList()
        }) + (if (w8a32Yolo11nPerTensorAsset in experimentalAssets) {
            listOf("w8a32_yolo11n_per_tensor" to "models/experimental/$w8a32Yolo11nPerTensorAsset")
        } else {
            emptyList()
        }) + (if (w8a32Yolo26n960PerTensorAsset in experimentalAssets) {
            listOf("w8a32_yolo26n_960_per_tensor" to "models/experimental/$w8a32Yolo26n960PerTensorAsset")
        } else {
            emptyList()
        })
        val requested = InstrumentationRegistry.getArguments().getString("modelFilter")
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        val models = if (requested == null) allModels else allModels.filter { it.first in requested }
        require(models.isNotEmpty()) { "No models matched modelFilter=$requested" }
        val report = JSONObject()
            .put("purpose", "diagnostic_not_baseline")
            .put("runtime", "LiteRT ${context.getString(R.string.ppe_litert_version)} CompiledModel")
            .put("packageName", context.packageName)
            .put("pluginSha256", JSONObject().apply {
                for (name in listOf("libLiteRtCompilerPlugin_MediaTek.so", "libLiteRtDispatch_MediaTek.so")) {
                    val file = File(context.applicationInfo.nativeLibraryDir, name)
                    put(name, if (file.isFile) sha256(file.readBytes()) else JSONObject.NULL)
                }
            })
            .put("modelSha256", JSONObject().apply {
                for ((name, asset) in models) {
                    put(name, sha256(context.assets.open(asset).use { it.readBytes() }))
                }
            })
            .put("input", "deterministic float32 gradient; see per-result inputShape and layout")
            .put("warmupRuns", 5)
            .put("measurementRuns", 30)
            .put("results", JSONArray())
        for ((name, asset) in models) {
            val size = if (name == "yolo26n_960_per_tensor" || name == "w8a32_yolo26n_960_per_tensor") 960 else 640
            val firstConv = name == "w8a32_first_conv" || name == "w8a32_first_conv_per_tensor"
            val input = FloatArray(if (firstConv) 642 * 642 * 3 else 3 * size * size) {
                i -> ((i * 37L + 17L) % 256L).toFloat() / 255f
            }
            for (accelerator in listOf(Accelerator.CPU, Accelerator.NPU)) {
                val result = JSONObject().put("model", name).put("acceleratorRequested", accelerator.name)
                    .put("inputShape", JSONArray(if (firstConv) listOf(1, 642, 642, 3) else listOf(1, 3, size, size)))
                    .put("inputLayout", if (firstConv) "NHWC" else "NCHW")
                Log.i(tag, "START $name ${accelerator.name}")
                try {
                    val timings = linkedMapOf<String, MutableList<Double>>()
                    fun timed(stage: String, action: () -> Unit) {
                        val before = SystemClock.elapsedRealtimeNanos()
                        action()
                        val ms = (SystemClock.elapsedRealtimeNanos() - before) / 1e6
                        timings.getOrPut(stage) { mutableListOf() }.add(ms)
                    }
                    var environment: Environment? = null
                    var model: CompiledModel? = null
                    try {
                        if (accelerator == Accelerator.NPU) {
                            timed("environmentCreate") {
                                environment = Environment.create(BuiltinNpuAcceleratorProvider(context.applicationContext))
                            }
                        }
                        timed("compiledModelCreate") {
                            model = if (environment == null) {
                                CompiledModel.create(context.assets, asset, CompiledModel.Options(accelerator))
                            } else {
                                CompiledModel.create(context.assets, asset, CompiledModel.Options(accelerator), environment!!)
                            }
                        }
                        val compiled = requireNotNull(model)
                        val inputs = compiled.createInputBuffers()
                        val outputs = compiled.createOutputBuffers()
                        try {
                            require(inputs.size == 1 && outputs.size == 1)
                            repeat(5) {
                                inputs[0].writeFloat(input)
                                compiled.run(inputs, outputs)
                                outputs[0].readFloat()
                            }
                            repeat(30) {
                                timed("inputWrite") { inputs[0].writeFloat(input) }
                                timed("invoke") { compiled.run(inputs, outputs) }
                                timed("outputRead") { outputs[0].readFloat() }
                            }
                            val values = outputs[0].readFloat()
                            result.put("outputCount", values.size)
                            result.put("outputFinite", values.all { it.isFinite() })
                            result.put("outputSample", JSONArray(values.take(16)))
                            result.put("outputMin", values.minOrNull()?.toDouble())
                            result.put("outputMax", values.maxOrNull()?.toDouble())
                        } finally {
                            inputs.forEach { it.close() }
                            outputs.forEach { it.close() }
                        }
                    } finally {
                        model?.close()
                        environment?.close()
                    }
                    val stats = JSONObject()
                    for ((stage, samples) in timings) {
                        val sorted = samples.sorted()
                        val p95 = sorted[(ceil(sorted.size * 0.95).toInt() - 1).coerceAtLeast(0)]
                        stats.put(stage, JSONObject()
                            .put("count", sorted.size)
                            .put("medianMs", sorted[sorted.size / 2])
                            .put("p95Ms", p95)
                            .put("firstMs", samples.first()))
                    }
                    result.put("stageTimings", stats).put("status", "PASS")
                    Log.i(tag, "DONE $name ${accelerator.name} $stats")
                } catch (failure: Throwable) {
                    result.put("status", "FAIL")
                        .put("error", "${failure.javaClass.simpleName}: ${failure.message}")
                    Log.e(tag, "FAIL $name ${accelerator.name}", failure)
                }
                report.getJSONArray("results").put(result)
            }
        }
        val directory = File(context.filesDir, "diagnostics").apply { mkdirs() }
        val file = File(directory, "ptq_fixed_input_microbenchmark.json")
        file.writeText(report.toString(2))
        Log.i(tag, "REPORT ${file.absolutePath}")
    }
}
