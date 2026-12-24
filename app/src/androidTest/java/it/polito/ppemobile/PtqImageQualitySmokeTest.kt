package it.polito.ppemobile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.BuiltinNpuAcceleratorProvider
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import it.polito.ppemobile.inference.writeRgbNchw
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import it.polito.ppemobile.inference.LocalModelCatalog
import it.polito.ppemobile.models.enums.CVModel
import it.polito.ppemobile.models.enums.LocalAcceleration
import it.polito.ppemobile.models.enums.LocalQuantization
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Four frozen, annotated test images per model. Diagnostic NPU quality screen, not mAP. */
class PtqImageQualitySmokeTest {
    private data class Box(val cls: Int, val score: Float, val x1: Float, val y1: Float,
                           val x2: Float, val y2: Float)
    private data class Spec(val name: String, val size: Int, val reference: String,
                            val candidate: String, val cpuCandidate: String)
    private val fourImages = listOf(
        "construction_image1.jpeg", "construction_image10.jpeg",
        "pictor__image_from_china(1015).jpg", "sh17__pexels-photo-9226957.jpeg"
    )
    private val specs = listOf(
        Spec("yolo26n_640", 640, "models/yolo26n_sh17_pictor_construction_v2_best_fp32.tflite",
            "models/experimental/yolo26n_640_w8a32_per_tensor.tflite",
            "models/experimental/yolo26n_640_w8a32_dynamic.tflite"),
        Spec("yolo11n_640", 640, "models/yolo11n_sh17_pictor_construction_v2_640_best_fp32.tflite",
            "models/experimental/yolo11n_640_w8a32_per_tensor.tflite",
            "models/experimental/yolo11n_640_w8a32_per_channel.tflite"),
        Spec("yolo26n_960", 960, "models/yolo26n_sh17_pictor_construction_v2_960_best_fp32.tflite",
            "models/experimental/yolo26n_960_w8a32_per_tensor.tflite",
            "models/experimental/yolo26n_960_w8a32_per_channel.tflite")
    )
    private val testAssets get() = InstrumentationRegistry.getInstrumentation().context.assets
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun compareRealImagesOnNpu() {
        val accelerator = Accelerator.valueOf(
            InstrumentationRegistry.getArguments().getString("accelerator") ?: "NPU")
        val sampleMode = InstrumentationRegistry.getArguments().getString("sampleMode") ?: "expanded"
        val selectionBytes = testAssets.open("samples/selection.json").use { it.readBytes() }
        val images = if (sampleMode == "four") fourImages else {
            val selected = JSONObject(selectionBytes.toString(Charsets.UTF_8)).getJSONArray("images")
            (0 until selected.length()).map { selected.getString(it) }
        }
        val report = JSONObject().put("purpose", "annotated_image_backend_quality_screen_not_map")
            .put("accelerator", accelerator.name)
            .put("sampleMode", sampleMode).put("selectionSha256", sha(selectionBytes))
            .put("sampleImages", images.size)
            .put("confidenceThreshold", 0.25).put("nmsIou", 0.45).put("matchIou", 0.5)
            .put("models", JSONArray())
        val requested = InstrumentationRegistry.getArguments().getString("modelFilter")
        for (spec in specs.filter { requested == null || requested == it.name }) {
            val item = JSONObject().put("name", spec.name).put("size", spec.size)
                .put("referenceSha256", sha(app.assets.open(spec.reference).use { it.readBytes() }))
                .put("candidateSha256", sha(app.assets.open(spec.candidate).use { it.readBytes() }))
                .put("cpuCandidateSha256", sha(app.assets.open(spec.cpuCandidate).use { it.readBytes() }))
                .put("images", JSONArray())
            report.getJSONArray("models").put(item)
            val reference = runCatching { infer(spec, spec.reference, item.getJSONArray("images"), "fp32", accelerator, images) }
            if (reference.isFailure) item.put("referenceError", reference.exceptionOrNull().toString())
            val candidate = runCatching { infer(spec, spec.candidate, item.getJSONArray("images"), "w8a32", accelerator, images) }
            if (candidate.isFailure) item.put("candidateError", candidate.exceptionOrNull().toString())
            if (accelerator == Accelerator.CPU) {
                val perChannel = runCatching { infer(spec, spec.cpuCandidate, item.getJSONArray("images"),
                    "w8a32_per_channel", accelerator, images) }
                if (perChannel.isFailure) item.put("cpuCandidateError", perChannel.exceptionOrNull().toString())
            }
            Log.i("PPE-IMAGE-SMOKE", "DONE ${spec.name}: $item")
            persist(report)
        }
    }

    /** Full held-out split. Prediction JSONL is scored on the host using frozen Ultralytics AP code. */
    @Test fun exportFrozenTestPredictions() {
        val args = InstrumentationRegistry.getArguments()
        val accelerator = Accelerator.valueOf(requireNotNull(args.getString("accelerator")))
        require(accelerator == Accelerator.GPU || accelerator == Accelerator.NPU)
        val spec = specs.single { it.name == requireNotNull(args.getString("modelFilter")) }
        val variant = requireNotNull(args.getString("variant"))
        require(variant == "fp32" || variant == "w8a32")
        val modelPath = if (variant == "fp32") spec.reference else spec.candidate
        val base = when (spec.name) {
            "yolo26n_640" -> CVModel.YOLO26N_V2
            "yolo11n_640" -> CVModel.YOLO11N_V2
            else -> CVModel.YOLO26N_V2_960
        }
        val selected = if (variant == "fp32") base else
            LocalModelCatalog.resolve(base, LocalQuantization.W8A32_DYNAMIC, LocalAcceleration.NPU)
        val modelHash = sha(app.assets.open(modelPath).use { it.readBytes() })
        require(modelHash == LocalModelCatalog.require(selected).artifactSha256)
        // ADB-created Android/data files can be hidden from the app by scoped-storage FUSE.
        // /data/local/tmp is readable by this debug test after an explicit shell-side chmod.
        val root = File("/data/local/tmp/ppe_device_map/${spec.size}")
        val imageDir = File(root, "images/test")
        val labelDir = File(root, "labels/test")
        val images = requireNotNull(imageDir.listFiles()) { "Missing image directory: ${imageDir.absolutePath}" }
            .filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }
            .sortedBy { it.name }
        require(images.size == 1107) { "Expected 1107 staged images, got ${images.size}" }
        require(images.all { File(labelDir, "${it.nameWithoutExtension}.txt").isFile })
        val reportDir = File(app.getExternalFilesDir(null), "diagnostics").apply { mkdirs() }
        val reportFile = File(reportDir, "device_map_${spec.name}_${accelerator.name}_$variant.jsonl")
        val env = if (accelerator == Accelerator.NPU)
            Environment.create(BuiltinNpuAcceleratorProvider(app.applicationContext)) else null
        try {
            val model = if (env != null) CompiledModel.create(app.assets, modelPath,
                CompiledModel.Options(accelerator), env)
                else CompiledModel.create(app.assets, modelPath, CompiledModel.Options(accelerator))
            try {
                val inputs = model.createInputBuffers()
                val outputs = model.createOutputBuffers()
                try {
                    require(inputs.size == 1 && outputs.size == 1)
                    reportFile.bufferedWriter().use { writer ->
                        writer.appendLine(JSONObject().put("recordType", "manifest")
                            .put("model", spec.name).put("variant", variant)
                            .put("accelerator", accelerator.name).put("artifactSha256", modelHash)
                            .put("images", images.size).put("confidenceThreshold", 0.001)
                            .put("nmsIou", 0.7).put("maxDetections", 300).toString())
                        val candidates = spec.size * spec.size / 64 + spec.size * spec.size / 256 +
                            spec.size * spec.size / 1024
                        for ((index, image) in images.withIndex()) {
                            val original = requireNotNull(BitmapFactory.decodeFile(image.absolutePath))
                            try {
                                val (tensor, scale, px, py) = preprocess(original, spec.size)
                                inputs[0].writeFloat(tensor)
                                model.run(inputs, outputs)
                                val raw = outputs[0].readFloat()
                                require(raw.size == 9 * candidates)
                                require(raw.all { it.isFinite() }) { "Non-finite output for ${image.name}" }
                                val boxes = decode(raw, candidates, original.width, original.height,
                                    spec.size, scale, px, py, 0.001f, 0.7f, 300)
                                writer.appendLine(JSONObject().put("recordType", "prediction")
                                    .put("image", image.name)
                                    .put("width", original.width).put("height", original.height)
                                    .put("detections", JSONArray(boxes.map { b ->
                                        JSONObject().put("class", b.cls).put("confidence", b.score.toDouble())
                                            .put("xyxy", JSONArray(listOf(b.x1, b.y1, b.x2, b.y2)
                                                .map { it.toDouble() }))
                                    })).toString())
                            } finally { original.recycle() }
                            if ((index + 1) % 50 == 0) {
                                writer.flush()
                                Log.i("PPE-DEVICE-MAP", "${spec.name} $variant ${accelerator.name}: ${index + 1}/1107")
                            }
                        }
                    }
                } finally {
                    inputs.forEach { it.close() }; outputs.forEach { it.close() }
                }
            } finally { model.close() }
        } finally { env?.close() }
        Log.i("PPE-DEVICE-MAP", "Completed ${reportFile.absolutePath}")
    }

    private fun infer(spec: Spec, modelPath: String, results: JSONArray, variant: String,
                      accelerator: Accelerator, images: List<String>) {
        val env = if (accelerator == Accelerator.NPU)
            Environment.create(BuiltinNpuAcceleratorProvider(app.applicationContext)) else null
        try {
            val model = if (env != null) CompiledModel.create(app.assets, modelPath,
                CompiledModel.Options(accelerator), env)
                else CompiledModel.create(app.assets, modelPath, CompiledModel.Options(accelerator))
            try {
                val inputs = model.createInputBuffers()
                val outputs = model.createOutputBuffers()
                try {
                    require(inputs.size == 1 && outputs.size == 1)
                    for (imageName in images) {
                        val testRoot = "samples/${spec.size}"
                        val original = testAssets.open("$testRoot/images/$imageName")
                            .use { BitmapFactory.decodeStream(it) }
                        requireNotNull(original)
                        val stem = imageName.substringBeforeLast('.')
                        val groundTruth = parseLabels(testAssets.open("$testRoot/labels/$stem.txt")
                            .bufferedReader().use { it.readText() })
                        val (tensor, scale, padX, padY) = preprocess(original, spec.size)
                        inputs[0].writeFloat(tensor)
                        model.run(inputs, outputs)
                        val raw = outputs[0].readFloat()
                        val candidates = spec.size * spec.size / 64 + spec.size * spec.size / 256 +
                            spec.size * spec.size / 1024
                        require(raw.size == 9 * candidates) { "unexpected output ${raw.size}" }
                        val boxes = decode(raw, candidates, original.width, original.height,
                            spec.size, scale, padX, padY)
                        val matches = greedyMatches(boxes, groundTruth)
                        val counts = IntArray(5)
                        boxes.forEach { counts[it.cls]++ }
                        val truthCounts = IntArray(5)
                        groundTruth.forEach { truthCounts[it.cls]++ }
                        val bestScores = FloatArray(5)
                        boxes.forEach { bestScores[it.cls] = max(bestScores[it.cls], it.score) }
                        results.put(JSONObject().put("variant", variant).put("image", imageName)
                            .put("gtCount", groundTruth.size).put("detectionCount", boxes.size)
                            .put("truePositiveAtIou50", matches.sum()).put("falsePositive", boxes.size - matches.sum())
                            .put("falseNegative", groundTruth.size - matches.sum())
                            .put("truePositiveByClass", JSONArray(matches.toList()))
                            .put("groundTruthByClass", JSONArray(truthCounts.toList()))
                            .put("countsByClass", JSONArray(counts.toList()))
                            .put("bestScoreByClass", JSONArray(bestScores.map { it.toDouble() }))
                            .put("nonfiniteOutputCount", raw.count { !it.isFinite() })
                            .put("detections", JSONArray(boxes.take(30).map { b ->
                                JSONObject().put("class", b.cls).put("confidence", b.score.toDouble())
                                    .put("xyxy", JSONArray(listOf(b.x1,b.y1,b.x2,b.y2).map { it.toDouble() }))
                            })))
                        original.recycle()
                    }
                } finally {
                    inputs.forEach { it.close() }
                    outputs.forEach { it.close() }
                }
            } finally { model.close() }
        } finally { env?.close() }
    }

    private fun preprocess(image: Bitmap, size: Int): Quad {
        val scale = min(size / image.width.toFloat(), size / image.height.toFloat())
        val w = (image.width * scale).roundToInt().coerceIn(1, size)
        val h = (image.height * scale).roundToInt().coerceIn(1, size)
        val px = (size - w) / 2f
        val py = (size - h) / 2f
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.rgb(114,114,114))
            drawBitmap(image, null, RectF(px,py,px+w,py+h), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        }
        val pixels = IntArray(size * size)
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
        val buffer = ByteBuffer.allocateDirect(3 * size * size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
        writeRgbNchw(pixels, buffer)
        val floats = FloatArray(3 * size * size)
        buffer.asFloatBuffer().get(floats)
        bitmap.recycle()
        return Quad(floats,scale,px,py)
    }
    private data class Quad(val tensor: FloatArray, val scale: Float, val padX: Float, val padY: Float)

    private fun parseLabels(text: String): List<Box> = text.lineSequence().mapNotNull { line ->
        val p = line.trim().split(Regex("\\s+"))
        if (p.size != 5) null else {
            val c = p[0].toInt(); val x = p[1].toFloat(); val y = p[2].toFloat()
            val w = p[3].toFloat(); val h = p[4].toFloat()
            Box(c,1f,x-w/2,y-h/2,x+w/2,y+h/2)
        }
    }.toList()

    private fun decode(raw: FloatArray, n: Int, width: Int, height: Int, size: Int,
                       scale: Float, px: Float, py: Float, conf: Float = 0.25f,
                       nmsIou: Float = 0.45f, maxDet: Int = 100): List<Box> {
        val candidates = ArrayList<Box>()
        for (i in 0 until n) {
            var cls = -1; var score = 0f
            for (c in 0 until 5) {
                val s = raw[(4+c)*n+i]
                if (s.isFinite() && s > score) { cls = c; score = s }
            }
            if (cls < 0 || score < conf) continue
            val x = raw[i]*size; val y = raw[n+i]*size
            val w = raw[2*n+i]*size; val h = raw[3*n+i]*size
            if (!x.isFinite() || !y.isFinite() || !w.isFinite() || !h.isFinite()) continue
            val x1 = ((x-w/2-px)/scale).coerceIn(0f,width.toFloat())/width
            val y1 = ((y-h/2-py)/scale).coerceIn(0f,height.toFloat())/height
            val x2 = ((x+w/2-px)/scale).coerceIn(0f,width.toFloat())/width
            val y2 = ((y+h/2-py)/scale).coerceIn(0f,height.toFloat())/height
            if (x2 > x1 && y2 > y1) candidates += Box(cls,score,x1,y1,x2,y2)
        }
        val chosen = ArrayList<Box>()
        for (box in candidates.sortedByDescending { it.score }) {
            if (chosen.none { it.cls == box.cls && iou(it,box) > nmsIou }) chosen += box
            if (chosen.size == maxDet) break
        }
        return chosen
    }
    private fun iou(a: Box, b: Box): Float {
        val area = max(0f,min(a.x2,b.x2)-max(a.x1,b.x1)) *
            max(0f,min(a.y2,b.y2)-max(a.y1,b.y1))
        val union = (a.x2-a.x1)*(a.y2-a.y1)+(b.x2-b.x1)*(b.y2-b.y1)-area
        return if (union > 0) area/union else 0f
    }
    private fun greedyMatches(boxes: List<Box>, truth: List<Box>): IntArray {
        val used = BooleanArray(truth.size); val matches = IntArray(5)
        for (box in boxes.sortedByDescending { it.score }) {
            val j = truth.indices.filter { !used[it] && truth[it].cls == box.cls }
                .maxByOrNull { iou(box, truth[it]) } ?: continue
            if (iou(box,truth[j]) >= 0.5f) { used[j] = true; matches[box.cls]++ }
        }
        return matches
    }
    private fun persist(report: JSONObject) {
        val dir = File(app.filesDir,"diagnostics").apply { mkdirs() }
        File(dir,"w8a32_per_tensor_real_image_smoke.json").writeText(report.toString(2))
    }
}
