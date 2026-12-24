package it.polito.ppemobile

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.inference.FrameProcessor
import it.polito.ppemobile.models.BoundingBox
import it.polito.ppemobile.models.enums.CVModel
import it.polito.ppemobile.models.enums.LocalAcceleration
import it.polito.ppemobile.models.enums.LocalQuantization
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Live diagnostic: CameraX + local NPU every fifth callback + LK in between.
 *  It writes only timings and box-comparison metadata; no camera images.
 */
class LiveLocalPersonFlowTest {
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private data class Box(val x1: Double, val y1: Double, val x2: Double, val y2: Double) {
        fun shifted(dx: Double, dy: Double) = Box(x1 + dx, y1 + dy, x2 + dx, y2 + dy)
        fun iou(other: Box): Double {
            val intersection = max(0.0, min(x2, other.x2) - max(x1, other.x1)) *
                max(0.0, min(y2, other.y2) - max(y1, other.y1))
            val a = (x2 - x1) * (y2 - y1)
            val b = (other.x2 - other.x1) * (other.y2 - other.y1)
            return if (a + b - intersection > 0) intersection / (a + b - intersection) else 0.0
        }
    }

    private class PersonTracker {
        private var anchor: Box? = null
        private var original = emptyArray<Point>()
        private var current = emptyArray<Point>()
        var pointFailures = 0
            private set
        fun predicted(): Box? {
            val box = anchor ?: return null
            if (current.size < 3) return null
            val dx = current.indices.map { current[it].x - original[it].x }.sorted()
            val dy = current.indices.map { current[it].y - original[it].y }.sorted()
            return box.shifted(dx[dx.size / 2], dy[dy.size / 2])
        }
        fun anchor(gray: Mat, box: Box) {
            val mask = Mat.zeros(gray.size(), CvType.CV_8UC1)
            val corners = MatOfPoint()
            try {
                Imgproc.rectangle(mask, Point(box.x1, box.y1), Point(box.x2, box.y2), Scalar(255.0), -1)
                Imgproc.goodFeaturesToTrack(gray, corners, 36, .01, 2.0, mask)
                current = corners.toArray().copyOf()
                original = current.copyOf()
                anchor = if (current.size >= 3) box else null
                if (anchor == null) pointFailures++
            } finally { mask.release(); corners.release() }
        }
        fun advance(previous: Mat, nextFrame: Mat): Double {
            if (anchor == null || current.size < 3) return 0.0
            val input = MatOfPoint2f(*current)
            val forward = MatOfPoint2f()
            val backward = MatOfPoint2f()
            val goodForward = MatOfByte()
            val goodBackward = MatOfByte()
            val forwardErr = MatOfFloat()
            val backwardErr = MatOfFloat()
            val start = SystemClock.elapsedRealtimeNanos()
            try {
                Video.calcOpticalFlowPyrLK(previous, nextFrame, input, forward,
                    goodForward, forwardErr, Size(15.0, 15.0), 2)
                Video.calcOpticalFlowPyrLK(nextFrame, previous, forward, backward,
                    goodBackward, backwardErr, Size(15.0, 15.0), 2)
                val moved = forward.toArray()
                val returned = backward.toArray()
                val a = goodForward.toArray()
                val b = goodBackward.toArray()
                val keep = current.indices.filter { i ->
                    a[i].toInt() != 0 && b[i].toInt() != 0 &&
                        hypot(returned[i].x - current[i].x,
                              returned[i].y - current[i].y) <= 1.5
                }
                current = keep.map { moved[it] }.toTypedArray()
                original = keep.map { original[it] }.toTypedArray()
                if (current.size < 3) { anchor = null; pointFailures++ }
                return (SystemClock.elapsedRealtimeNanos() - start) / 1e6
            } finally {
                input.release(); forward.release(); backward.release()
                goodForward.release(); goodBackward.release(); forwardErr.release(); backwardErr.release()
            }
        }
    }

    private fun stats(values: List<Double>, unit: String = "Ms"): JSONObject {
        if (values.isEmpty()) return JSONObject().put("count", 0)
        val sorted = values.sorted()
        fun percentile(p: Double) = sorted[(ceil(sorted.size * p).toInt() - 1).coerceIn(0, sorted.lastIndex)]
        return JSONObject().put("count", sorted.size).put("median$unit", sorted[sorted.size / 2])
            .put("p95$unit", percentile(.95)).put("min$unit", sorted.first())
            .put("max$unit", sorted.last())
    }

    private fun grayOriented(proxy: ImageProxy): Mat {
        val raw = proxy.toBitmap()
        val rotation = proxy.imageInfo.rotationDegrees
        val oriented: Bitmap = if (rotation == 0) raw else {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also { raw.recycle() }
        }
        val rgba = Mat()
        val gray = Mat()
        val small = Mat()
        try {
            Utils.bitmapToMat(oriented, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.resize(gray, small, Size(540.0, 540.0 * oriented.height / oriented.width),
                0.0, 0.0, Imgproc.INTER_AREA)
            return small
        } finally {
            oriented.recycle(); rgba.release(); gray.release()
        }
    }

    @Test fun trackPersonBetweenLocalDetections() {
        assertTrue(OpenCVLoader.initLocal())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertTrue("Camera permission missing", ContextCompat.checkSelfPermission(context,
            Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
        val owner = Owner()
        val executor = Executors.newSingleThreadExecutor()
        val processor = FrameProcessor(context)
        processor.selectModel(CVModel.YOLO26N_V2, LocalAcceleration.NPU, LocalQuantization.FP32)
        processor.warmUp(CVModel.YOLO26N_V2)
        val durations = mutableListOf<Double>()
        val flowMs = mutableListOf<Double>()
        val npuMs = mutableListOf<Double>()
        val comparisonIoU = mutableListOf<Double>()
        val personAreas = mutableListOf<Double>()
        val personAreaTimeline = JSONArray()
        val comparisonTimeline = JSONArray()
        val tracker = PersonTracker()
        val captureStarted = AtomicBoolean(false)
        var callbacks = 0
        var allCallbacks = 0
        var detectorCalls = 0
        var detectedPeople = 0
        var lastCallbackNs = 0L
        var previous: Mat? = null
        var failure: Throwable? = null
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        analysis.setAnalyzer(executor) { proxy ->
            try {
                val now = SystemClock.elapsedRealtimeNanos()
                if (captureStarted.get() && lastCallbackNs > 0) durations += (now - lastCallbackNs) / 1e6
                lastCallbackNs = now
                val gray = grayOriented(proxy)
                try {
                    previous?.let { prior ->
                        val elapsed = tracker.advance(prior, gray)
                        if (captureStarted.get() && elapsed > 0) flowMs += elapsed
                    }
                    allCallbacks++
                    if (captureStarted.get()) callbacks++
                    if (allCallbacks % 5 == 1) {
                        if (captureStarted.get()) detectorCalls++
                        val started = SystemClock.elapsedRealtimeNanos()
                        val result = processor.processFrame(proxy)
                        if (captureStarted.get()) npuMs += (SystemClock.elapsedRealtimeNanos() - started) / 1e6
                        val person = result.persons.maxByOrNull { it.globalConfidence }
                        if (person != null) {
                            if (captureStarted.get()) detectedPeople++
                            val b: BoundingBox = person.personBox
                            val area = (b.width * b.height).toDouble()
                            if (captureStarted.get()) {
                                personAreas += area
                                personAreaTimeline.put(JSONObject().put("timeMs", SystemClock.elapsedRealtime())
                                    .put("area", area))
                            }
                            val actual = Box((b.x * gray.cols()).toDouble(), (b.y * gray.rows()).toDouble(),
                                ((b.x + b.width) * gray.cols()).toDouble(),
                                ((b.y + b.height) * gray.rows()).toDouble())
                            tracker.predicted()?.let {
                                val iou = it.iou(actual)
                                if (captureStarted.get()) {
                                    comparisonIoU += iou
                                    comparisonTimeline.put(JSONObject().put("timeMs", SystemClock.elapsedRealtime())
                                        .put("iou", iou))
                                }
                            }
                            tracker.anchor(gray, actual)
                        }
                    }
                    previous?.release()
                    previous = gray.clone()
                } finally { gray.release() }
            } catch (error: Throwable) {
                failure = error
                Log.e("PPE-LK-LIVE", "Analyzer failed", error)
            } finally { proxy.close() }
        }
        val provider = ProcessCameraProvider.getInstance(context).get(10, TimeUnit.SECONDS)
        val startSignal = File(context.filesDir, "lk_live_start.signal")
        startSignal.delete()
        try {
            instrumentation.runOnMainSync {
                owner.registry.currentState = Lifecycle.State.RESUMED
                provider.unbindAll()
                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
            }
            // Arm the camera first. The host sends an explicit signal via
            // `adb shell run-as ... touch files/lk_live_start.signal` once the
            // user has received the go-ahead. No camera images are saved.
            Log.i("PPE-LK-LIVE", "READY_FOR_START_SIGNAL")
            val deadline = SystemClock.elapsedRealtime() + 90_000L
            while (!startSignal.exists() && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(100)
            }
            assertTrue("Timed out waiting for host start signal", startSignal.exists())
            startSignal.delete()
            captureStarted.set(true)
            Log.i("PPE-LK-LIVE", "CAPTURE_STARTED")
            Thread.sleep(25_000)
            captureStarted.set(false)
        } finally {
            instrumentation.runOnMainSync {
                provider.unbindAll()
                owner.registry.currentState = Lifecycle.State.DESTROYED
            }
            executor.shutdown()
            executor.awaitTermination(5, TimeUnit.SECONDS)
            previous?.release()
            processor.close()
        }
        failure?.let { throw AssertionError("Camera analyzer failure", it) }
        assertTrue("No camera callbacks", callbacks > 10)
        val report = JSONObject()
            .put("purpose", "live_camera_local_npu_person_tracker_diagnostic")
            .put("device", android.os.Build.MODEL)
            .put("opencvVersion", Core.VERSION)
            .put("durationSeconds", 25)
            .put("callbacks", callbacks)
            .put("detectorCalls", detectorCalls)
            .put("personDetections", detectedPeople)
            .put("trackerPointFailures", tracker.pointFailures)
            .put("callbackInterval", stats(durations))
            .put("lkStep", stats(flowMs))
            .put("localNpuProcess", stats(npuMs))
            .put("trackerVsNextNpuIoU", stats(comparisonIoU, ""))
            .put("personAreaMin", personAreas.minOrNull())
            .put("personAreaMax", personAreas.maxOrNull())
            .put("personAreaTimeline", personAreaTimeline)
            .put("trackerVsNextNpuIoUTimeline", comparisonTimeline)
            .put("note", "No GT: IoU compares tracker to later local NPU detection; no PPE accuracy claim")
        val output = File(context.getExternalFilesDir(null), "lk_live_local_person.json")
        output.writeText(report.toString(2))
        Log.i("PPE-LK-LIVE", "RESULT $report")
        Log.i("PPE-LK-LIVE", "OUTPUT ${output.absolutePath}")
    }
}
