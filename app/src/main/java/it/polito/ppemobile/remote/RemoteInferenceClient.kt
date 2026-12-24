package it.polito.ppemobile.remote

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import it.polito.ppemobile.models.BoundingBox
import it.polito.ppemobile.models.DetectionResult
import it.polito.ppemobile.models.InferenceDiagnostics
import it.polito.ppemobile.models.PostNmsDetection
import it.polito.ppemobile.domain.QualityFeatureExtractor
import it.polito.ppemobile.models.PPEDetection
import it.polito.ppemobile.models.PersonDetection
import it.polito.ppemobile.models.RemoteInferenceMetrics
import it.polito.ppemobile.models.TimingMark
import it.polito.ppemobile.domain.FrameTimingRecorder
import it.polito.ppemobile.models.enums.PPEType
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class EncodedRemoteFrame(
    val bytes: ByteArray,
    val encodeMs: Float
)

data class RemoteServerStatus(
    val ready: Boolean,
    val apiVersion: String,
    val modelId: String,
    val modelVersion: String,
    val modelSha256: String?,
    val runtime: String,
    val device: String,
    val inputSize: Int,
    val gpuName: String?,
    val gpuUtilizationPercent: Int?,
    val gpuMemoryUsedMiB: Float?,
    val gpuMemoryTotalMiB: Float?,
    val roundTripMs: Float
)

data class RemoteInferenceResult(
    val detectionResult: DetectionResult,
    val metrics: RemoteInferenceMetrics
)

class RemoteRequestException(
    val stage: String,
    val code: String,
    val httpStatus: Int? = null,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

class RemoteInferenceClient(
    private val baseUrl: String,
    private val connectTimeoutMs: Int = 2_500,
    private val readTimeoutMs: Int = 5_000
) {
    fun encodeFrame(imageProxy: ImageProxy, jpegQuality: Int): EncodedRemoteFrame {
        val started = SystemClock.elapsedRealtimeNanos()
        val rawBitmap = imageProxy.toBitmap()
        val orientedBitmap = rotateBitmap(rawBitmap, imageProxy.imageInfo.rotationDegrees)
        if (orientedBitmap !== rawBitmap) rawBitmap.recycle()
        try {
            return EncodedRemoteFrame(
                bytes = compressBitmapJpeg(orientedBitmap, jpegQuality),
                encodeMs = elapsedMs(started)
            )
        } finally {
            orientedBitmap.recycle()
        }
    }

    fun status(): RemoteServerStatus {
        val started = SystemClock.elapsedRealtimeNanos()
        val connection = openConnection("/v1/status").apply {
            requestMethod = "GET"
        }
        val (statusCode, responseBytes) = execute(connection)
        check(statusCode in 200..299) { apiError(statusCode, responseBytes) }
        val body = JSONObject(responseBytes.toString(Charsets.UTF_8))
        val model = body.getJSONObject("model")
        val gpu = body.optJSONObject("gpu")
        return RemoteServerStatus(
            ready = body.optString("status") == "ready",
            apiVersion = body.getString("apiVersion"),
            modelId = model.getString("modelId"),
            modelVersion = model.getString("modelVersion"),
            modelSha256 = model.optString("modelSha256").takeIf { it.matches(Regex("[a-fA-F0-9]{64}")) },
            runtime = model.getString("runtime"),
            device = model.getString("device"),
            inputSize = model.getInt("inputSize"),
            gpuName = gpu?.optString("name")?.takeIf { it.isNotBlank() },
            gpuUtilizationPercent = gpu?.optInt("utilizationPercent"),
            gpuMemoryUsedMiB = gpu?.optDouble("memoryUsedMiB")?.toFloat(),
            gpuMemoryTotalMiB = gpu?.optDouble("memoryTotalMiB")?.toFloat(),
            roundTripMs = elapsedMs(started)
        )
    }

    fun infer(
        encodedFrame: EncodedRemoteFrame,
        frameId: String,
        sequenceNumber: Int,
        captureTimestampMs: Long,
        modelId: String,
        expectedModelVersion: String,
        expectedModelSha256: String,
        selectedClasses: List<String>,
        timing: FrameTimingRecorder? = null
    ): RemoteInferenceResult {
        val boundary = "PPE-${UUID.randomUUID()}"
        val metadata = JSONObject().apply {
            put("apiVersion", API_VERSION)
            put("frameId", frameId)
            put("sequenceNumber", sequenceNumber)
            put("captureTimestampMs", captureTimestampMs)
            put("modelId", modelId)
            put("selectedClasses", JSONArray(selectedClasses))
        }.toString()

        val requestBody = ByteArrayOutputStream().use { output ->
            fun text(value: String) = output.write(value.toByteArray(Charsets.UTF_8))
            text("--$boundary\r\n")
            text("Content-Disposition: form-data; name=\"metadata\"\r\n")
            text("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            text(metadata)
            text("\r\n--$boundary\r\n")
            text("Content-Disposition: form-data; name=\"frame\"; filename=\"$frameId.jpg\"\r\n")
            text("Content-Type: image/jpeg\r\n\r\n")
            output.write(encodedFrame.bytes)
            text("\r\n--$boundary--\r\n")
            output.toByteArray()
        }
        timing?.mark(TimingMark.REQUEST_BUILD_END)

        val started = SystemClock.elapsedRealtimeNanos()
        timing?.mark(TimingMark.HTTP_START, started)
        val connection = openConnection("/v1/inference").apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setFixedLengthStreamingMode(requestBody.size)
        }
        var stage = "UPLOAD"
        try {
            connection.outputStream.use { it.write(requestBody) }
            timing?.mark(TimingMark.UPLOAD_END)
            stage = "RESPONSE"
            val (statusCode, responseBytes) = execute(connection)
            timing?.mark(TimingMark.RESPONSE_BODY_END)
            val roundTripMs = elapsedMs(started)
            if (statusCode !in 200..299) {
                val code = runCatching { JSONObject(responseBytes.toString(Charsets.UTF_8))
                    .getJSONObject("error").getString("code") }.getOrNull() ?: "HTTP_ERROR"
                throw RemoteRequestException(stage, code, statusCode, apiError(statusCode, responseBytes))
            }
            stage = "RESPONSE_VALIDATION"
            val body = JSONObject(responseBytes.toString(Charsets.UTF_8))
            if (body.optString("apiVersion") != API_VERSION || body.optString("frameId") != frameId) {
                throw RemoteRequestException(stage, "RESPONSE_IDENTITY_MISMATCH", message = "Unexpected API version or frame ID")
            }
            val parsed = parseInference(
                body = body,
                encodedFrame = encodedFrame,
                encodedBytes = encodedFrame.bytes.size.toLong(),
                responseBytes = responseBytes.size.toLong(),
                roundTripMs = roundTripMs,
                expectedModelId = modelId,
                expectedModelVersion = expectedModelVersion,
                expectedModelSha256 = expectedModelSha256
            )
            timing?.mark(TimingMark.RESPONSE_PARSE_END)
            return parsed
        } catch (exception: Exception) {
            if (exception is RemoteRequestException) throw exception
            throw RemoteRequestException(stage, if (stage == "RESPONSE_VALIDATION") "INVALID_RESPONSE" else "NETWORK_ERROR",
                message = exception.message ?: exception.javaClass.simpleName, cause = exception)
        } finally {
            connection.disconnect()
        }
    }

    private fun parseInference(
        body: JSONObject,
        encodedFrame: EncodedRemoteFrame,
        encodedBytes: Long,
        responseBytes: Long,
        roundTripMs: Float,
        expectedModelId: String,
        expectedModelVersion: String,
        expectedModelSha256: String
    ): RemoteInferenceResult {
        val detections = body.getJSONArray("detections")
        val personById = linkedMapOf<String, MutablePerson>()
        val maxConfidence = linkedMapOf<String, Float>()
        for (index in 0 until detections.length()) {
            val detection = detections.getJSONObject(index)
            val className = detection.getString("className")
            val confidence = detection.getDouble("confidence").toFloat()
            maxConfidence[className] = maxOf(maxConfidence[className] ?: 0f, confidence)
            if (className == "person") {
                val id = detection.getString("detectionId")
                personById[id] = MutablePerson(
                    id = id,
                    box = detection.getJSONObject("boxNormalized").toBoundingBox(),
                    confidence = confidence
                )
            }
        }
        for (index in 0 until detections.length()) {
            val detection = detections.getJSONObject(index)
            val ppeType = detection.getString("className").toPpeType() ?: continue
            val personId = detection.optString("associatedPersonId").takeIf { it.isNotBlank() } ?: continue
            personById[personId]?.ppe?.add(
                PPEDetection(
                    ppeType = ppeType,
                    boundingBox = detection.getJSONObject("boxNormalized").toBoundingBox(),
                    confidence = detection.getDouble("confidence").toFloat()
                )
            )
        }
        val image = body.getJSONObject("image")
        val timing = body.getJSONObject("timing")
        val model = body.getJSONObject("model")
        val actualHash = model.optString("modelSha256")
        if (!(model.getString("modelId") == expectedModelId &&
            model.getString("modelVersion") == expectedModelVersion &&
            actualHash.equals(expectedModelSha256, ignoreCase = true))) {
            throw RemoteRequestException("RESPONSE_VALIDATION", "MODEL_IDENTITY_MISMATCH",
                message = "Remote model identity changed during acquisition; response rejected")
        }
        val frameWidth = image.getInt("width")
        val frameHeight = image.getInt("height")
        val geometry = QualityFeatureExtractor.squareGeometry(frameWidth, frameHeight,
            model.getInt("inputSize"), "REMOTE_DERIVED_SQUARE")
        val allDetections = body.optJSONArray("allDetections")
        val rawDetections = allDetections?.let { array ->
            (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val box = item.getJSONObject("boxNormalized").toBoundingBox()
                PostNmsDetection(
                    detectionId = item.getString("detectionId"),
                    className = item.getString("className"),
                    confidence = item.getDouble("confidence").toFloat(),
                    boxNormalized = box,
                    boxModelPixels = QualityFeatureExtractor.modelBox(box, frameWidth, frameHeight, geometry),
                    associatedPersonId = if (item.isNull("associatedPersonId")) null
                        else item.getString("associatedPersonId")
                )
            }
        }
        val postprocess = body.optJSONObject("postprocess")
        val totalServerMs = timing.getDouble("totalServerMs").toFloat()
        return RemoteInferenceResult(
            detectionResult = DetectionResult(
                persons = personById.values.map { person ->
                    PersonDetection(
                        personId = person.id,
                        personBox = person.box,
                        ppeDetections = person.ppe.sortedByDescending { it.confidence },
                        globalConfidence = person.confidence
                    )
                },
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                inferenceDiagnostics = InferenceDiagnostics(
                    maxConfidenceByClass = maxConfidence,
                    candidatesAboveThreshold = null,
                    detectionsAfterNms = detections.length(),
                    confidenceThreshold = postprocess?.getDouble("confidenceThreshold")?.toFloat(),
                    iouThreshold = postprocess?.getDouble("iouThreshold")?.toFloat(),
                    maxDetections = postprocess?.getInt("maxDetections"),
                    outputLimitReached = postprocess?.getBoolean("outputLimitReached")
                ),
                postNmsDetections = rawDetections,
                postNmsComplete = rawDetections != null && postprocess != null &&
                    postprocess.has("outputLimitReached") && !postprocess.optBoolean("outputLimitReached"),
                modelInputGeometry = geometry
            ),
            metrics = RemoteInferenceMetrics(
                apiVersion = body.getString("apiVersion"),
                modelId = model.getString("modelId"),
                modelVersion = model.getString("modelVersion"),
                modelSha256 = actualHash,
                device = model.getString("device"),
                inputSize = model.getInt("inputSize"),
                encodedBytes = encodedBytes,
                responseBytes = responseBytes,
                encodeMs = encodedFrame.encodeMs,
                roundTripMs = roundTripMs,
                transportAndApiOverheadMs = (roundTripMs - totalServerMs).coerceAtLeast(0f),
                queueMs = timing.getDouble("queueMs").toFloat(),
                decodeMs = timing.getDouble("decodeMs").toFloat(),
                preprocessMs = timing.getDouble("preprocessMs").toFloat(),
                inferenceMs = timing.getDouble("inferenceMs").toFloat(),
                postprocessMs = timing.getDouble("postprocessMs").toFloat(),
                totalServerMs = totalServerMs,
                serverReceiveTimestampMs = body.getLong("serverReceiveTimestampMs"),
                serverCompleteTimestampMs = body.getLong("serverCompleteTimestampMs")
            )
        )
    }

    private fun openConnection(path: String): HttpURLConnection =
        (URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            useCaches = false
            setRequestProperty("Accept", "application/json")
        }

    private fun execute(connection: HttpURLConnection): Pair<Int, ByteArray> = try {
        val statusCode = connection.responseCode
        val stream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
        statusCode to (stream?.use { it.readBytes() } ?: ByteArray(0))
    } finally {
        connection.disconnect()
    }

    private fun apiError(statusCode: Int, responseBytes: ByteArray): String {
        val raw = responseBytes.toString(Charsets.UTF_8)
        val message = runCatching {
            JSONObject(raw).getJSONObject("error").getString("message")
        }.getOrNull()
        return "Remote server HTTP $statusCode${message?.let { ": $it" } ?: ""}"
    }

    private fun JSONObject.toBoundingBox() = BoundingBox(
        x = getDouble("x").toFloat(),
        y = getDouble("y").toFloat(),
        width = getDouble("width").toFloat(),
        height = getDouble("height").toFloat()
    )

    private fun rotateBitmap(source: Bitmap, rotationDegrees: Int): Bitmap {
        if (rotationDegrees % 360 == 0) return source
        val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private fun elapsedMs(startedNanos: Long): Float =
        (SystemClock.elapsedRealtimeNanos() - startedNanos) / 1_000_000f

    private data class MutablePerson(
        val id: String,
        val box: BoundingBox,
        val confidence: Float,
        val ppe: MutableList<PPEDetection> = mutableListOf()
    )

    private fun String.toPpeType(): PPEType? = when (this) {
        "helmet" -> PPEType.HELMET
        "safety_vest" -> PPEType.SAFETY_VEST
        "gloves" -> PPEType.GLOVES
        "safety_boots" -> PPEType.BOOTS
        else -> null
    }

    companion object {
        const val API_VERSION = "1.0"
        const val YOLO26N_640_MODEL_ID = "yolo26n-ppe-v2-640"
    }
}

/** The same Android JPEG encoder is used by acquisition and the color golden-image test. */
internal fun compressBitmapJpeg(bitmap: Bitmap, quality: Int): ByteArray = ByteArrayOutputStream().use { output ->
    check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), output)) {
        "Unable to encode camera frame as JPEG"
    }
    output.toByteArray()
}
