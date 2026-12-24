package it.polito.ppemobile

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.inference.LocalModelCatalog
import it.polito.ppemobile.inference.YoloDetector
import it.polito.ppemobile.models.enums.CVModel
import it.polito.ppemobile.models.enums.LocalAcceleration
import it.polito.ppemobile.models.enums.LocalQuantization
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Explicit replay entry point; never called by the production acquisition flow. */
class QualityReplayNpuTest {
    @Test fun replayPreparedFrames() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val root = File(args.getString("inputDir") ?: "/data/local/tmp/ppe_quality_replay")
        val csv = File(root, "frames.csv")
        require(csv.isFile) { "Missing ${csv.absolutePath}" }
        val lines = csv.readLines(Charsets.UTF_8)
        val columns = lines.first().split(',')
        val keyCol = columns.indexOf("frame_key")
        val pathCol = columns.indexOf("image_path")
        val widthCol = columns.indexOf("width")
        val heightCol = columns.indexOf("height")
        require(listOf(keyCol, pathCol, widthCol, heightCol).all { it >= 0 })
        val records = lines.drop(1).filter { it.isNotBlank() }.map { it.split(',') }
        require(records.isNotEmpty())
        val maxFrames = args.getString("maxFrames")?.toInt() ?: records.size
        require(maxFrames in 1..records.size)
        val definition = LocalModelCatalog.require(CVModel.YOLO26N_V2)
        val modelHash = MessageDigest.getInstance("SHA-256")
            .digest(app.assets.open(definition.assetPath).use { it.readBytes() })
            .joinToString("") { "%02x".format(it) }
        require(modelHash == definition.artifactSha256) { "Local model artifact mismatch" }
        val outputDir = File(app.getExternalFilesDir(null), "quality_replay").apply { mkdirs() }
        val output = File(outputDir, "local_npu_${System.currentTimeMillis()}.jsonl")
        YoloDetector(app, definition, acceleration = LocalAcceleration.NPU,
            quantization = LocalQuantization.FP32).use { detector ->
            detector.warmUp()
            val info = requireNotNull(detector.executionInfo)
            require(info.configuredBackend == "NPU" && info.fallbackReason == null) {
                "NPU placement failed: $info"
            }
            output.bufferedWriter().use { writer ->
                writer.appendLine(JSONObject().put("recordType", "manifest")
                    .put("model", "YOLO26n_640_fp32")
                    .put("artifactSha256", modelHash)
                    .put("backend", info.configuredBackend)
                    .put("source", csv.absolutePath)
                    .put("frameCount", maxFrames)
                    .put("boxCoordinates", "xyxy_pixels_of_extracted_upright_frame")
                    .toString())
                for ((index, fields) in records.take(maxFrames).withIndex()) {
                    val key = fields[keyCol]
                    val relative = fields[pathCol]
                    require(!relative.contains("..") && !relative.startsWith('/'))
                    val image = File(root, relative)
                    val bitmap = requireNotNull(BitmapFactory.decodeFile(image.absolutePath)) {
                        "Cannot decode ${image.absolutePath}"
                    }
                    try {
                        require(bitmap.width == fields[widthCol].toInt() &&
                            bitmap.height == fields[heightCol].toInt()) { "Dimensions differ: $key" }
                        val result = detector.detectBitmap(bitmap)
                        require(detector.executionInfo?.configuredBackend == "NPU")
                        val detections = JSONArray(result.detections.map { detection ->
                            val box = detection.box
                            JSONObject().put("classId", detection.classId)
                                .put("className", definition.classNames[detection.classId])
                                .put("confidence", detection.confidence.toDouble())
                                .put("xyxy", JSONArray(listOf(
                                    box.x1 * bitmap.width, box.y1 * bitmap.height,
                                    box.x2 * bitmap.width, box.y2 * bitmap.height
                                ).map { it.toDouble() }))
                        })
                        writer.appendLine(JSONObject().put("recordType", "prediction")
                            .put("frameKey", key).put("frameWidth", bitmap.width)
                            .put("frameHeight", bitmap.height)
                            .put("detections", detections).toString())
                    } finally {
                        bitmap.recycle()
                    }
                    if ((index + 1) % 20 == 0) {
                        writer.flush()
                        Log.i("PPE-QUALITY-REPLAY", "${index + 1}/$maxFrames")
                    }
                }
            }
        }
        Log.i("PPE-QUALITY-REPLAY", "OUTPUT ${output.absolutePath}")
    }
}
