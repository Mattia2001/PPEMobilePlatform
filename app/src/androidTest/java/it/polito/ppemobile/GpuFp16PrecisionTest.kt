package it.polito.ppemobile

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import it.polito.ppemobile.inference.FrameProcessor
import it.polito.ppemobile.models.enums.CVModel
import it.polito.ppemobile.models.enums.LocalAcceleration
import it.polito.ppemobile.models.enums.LocalQuantization
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

/** Fixed-tensor diagnostic; excludes camera, preprocessing, NMS, and UI. */
class GpuFp16PrecisionTest {
    @Test fun appSelectionUsesExplicitGpuPrecision() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        FrameProcessor(context).use { processor ->
            for (model in listOf(CVModel.YOLO11N_V2, CVModel.YOLO26N_V2, CVModel.YOLO26N_V2_960)) {
                for ((quantization, expected) in listOf(
                    LocalQuantization.FP32 to "FP32",
                    LocalQuantization.FP16_GPU to "FP16"
                )) {
                    processor.selectModel(model, LocalAcceleration.GPU, quantization)
                    processor.warmUp()
                    val info = requireNotNull(processor.executionInfo())
                    assertEquals("GPU", info.configuredBackend)
                    assertEquals(expected, info.gpuPrecisionConfigured)
                    assertTrue(info.runtimeApi.contains("2.2.0"))
                }
            }
        }
    }

    @Test fun compareExplicitGpuFp32AndFp16() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val asset = "models/yolo26n_sh17_pictor_construction_v2_best_fp32.tflite"
        val input = FloatArray(3 * 640 * 640) { i -> ((i * 37L + 17L) % 256L) / 255f }
        val modelHash = MessageDigest.getInstance("SHA-256")
            .digest(context.assets.open(asset).use { it.readBytes() })
            .joinToString("") { "%02x".format(it) }
        val report = JSONObject()
            .put("purpose", "fixed_tensor_precision_diagnostic_not_baseline")
            .put("runtime", context.getString(R.string.ppe_litert_version))
            .put("packageName", context.packageName)
            .put("modelSha256", modelHash)
            .put("input", "deterministic NCHW float32 gradient")
        val results = linkedMapOf<String, FloatArray>()
        val directory = File(context.filesDir, "diagnostics").apply { mkdirs() }
        val file = File(directory, "gpu_fp16_precision.json")
        try {
            for (precision in listOf(
                CompiledModel.GpuOptions.Precision.FP32,
                CompiledModel.GpuOptions.Precision.FP16
            )) {
                val options = CompiledModel.Options(Accelerator.GPU).apply {
                    gpuOptions = CompiledModel.GpuOptions(precision = precision)
                }
                val start = SystemClock.elapsedRealtimeNanos()
                CompiledModel.create(context.assets, asset, options).use { model ->
                    val compileMs = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                    val inputs = model.createInputBuffers()
                    val outputs = model.createOutputBuffers()
                    try {
                        require(inputs.size == 1 && outputs.size == 1)
                        repeat(5) {
                            inputs[0].writeFloat(input)
                            model.run(inputs, outputs)
                            outputs[0].readFloat()
                        }
                        val times = mutableListOf<Double>()
                        repeat(20) {
                            inputs[0].writeFloat(input)
                            val before = SystemClock.elapsedRealtimeNanos()
                            model.run(inputs, outputs)
                            times += (SystemClock.elapsedRealtimeNanos() - before) / 1e6
                            outputs[0].readFloat()
                        }
                        val result = outputs[0].readFloat()
                        assertTrue("Non-finite ${precision.name} output", result.all { it.isFinite() })
                        results[precision.name] = result
                        report.put(precision.name, JSONObject()
                            .put("configuredGpuPrecision", precision.name)
                            .put("compileMs", compileMs)
                            .put("medianInvokeMs", times.sorted()[times.size / 2])
                            .put("invokeSamplesMs", JSONArray(times))
                            .put("outputCount", result.size)
                            .put("outputFinite", true)
                            .put("outputSample", JSONArray(result.take(16))))
                    } finally {
                        inputs.forEach { it.close() }
                        outputs.forEach { it.close() }
                    }
                }
            }
            val fp32 = requireNotNull(results["FP32"])
            val fp16 = requireNotNull(results["FP16"])
            require(fp32.size == fp16.size)
            report.put("maxAbsoluteOutputDifference", fp32.indices.maxOf { abs(fp32[it] - fp16[it]).toDouble() })
            report.put("meanAbsoluteOutputDifference", fp32.indices.map { abs(fp32[it] - fp16[it]).toDouble() }.average())
            report.put("status", "PASS")
        } catch (failure: Throwable) {
            report.put("status", "FAIL")
            report.put("error", "${failure.javaClass.simpleName}: ${failure.message}")
            throw failure
        } finally {
            file.writeText(report.toString(2))
        }
    }
}
