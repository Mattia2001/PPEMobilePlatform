package it.polito.ppemobile.inference

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import it.polito.ppemobile.domain.QualityFeatureExtractor
import it.polito.ppemobile.models.BoundingBox
import it.polito.ppemobile.models.DetectionResult
import it.polito.ppemobile.models.PostNmsDetection
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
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
import java.util.ArrayDeque
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Causal 48-frame grayscale ring and forward/backward batched Lucas–Kanade.
 * The source image must still be in the ring when its remote answer arrives.
 * A missing source is rejected rather than extrapolated from a wrong frame.
 */
class RemoteBoxFlow(private val capacity: Int = 48) {
    private data class Frame(val id: Long, val gray: Mat)
    private data class Track(val detection: PostNmsDetection,
                             var origin: List<Point>, var current: List<Point>)
    private val ring = ArrayDeque<Frame>()
    private var tracks: List<Track>? = null
    private var sourceId: Long = -1
    private var width = 0
    private var height = 0
    var lastStepMs: Double = 0.0
        private set
    var lastCatchupMs: Double = 0.0
        private set
    var expiredResponses: Int = 0
        private set

    init { require(capacity >= 2); require(OpenCVLoader.initLocal()) { "OpenCV unavailable" } }

    @Synchronized fun push(id: Long, proxy: ImageProxy) {
        val gray = grayOriented(proxy)
        val previous = ring.peekLast()
        require(previous == null || id > previous.id) { "LK frame order regressed" }
        width = gray.cols(); height = gray.rows()
        ring.addLast(Frame(id, gray))
        lastStepMs = 0.0
        if (tracks != null && previous != null) {
            val begin = SystemClock.elapsedRealtimeNanos()
            advance(previous.gray, gray)
            lastStepMs = (SystemClock.elapsedRealtimeNanos() - begin) / 1e6
        }
        while (ring.size > capacity) ring.removeFirst().gray.release()
    }

    @Synchronized fun clearActive() { tracks = null; sourceId = -1 }

    @Synchronized fun close() {
        clearActive()
        while (ring.isNotEmpty()) ring.removeFirst().gray.release()
    }

    @Synchronized fun arrival(id: Long, detections: List<PostNmsDetection>): Boolean {
        val frames = ring.toList()
        val offset = frames.indexOfFirst { it.id == id }
        if (offset < 0 || id <= sourceId) { expiredResponses++; return false }
        val source = frames[offset].gray
        val begin = SystemClock.elapsedRealtimeNanos()
        tracks = detections.map { detection ->
            val b = detection.boxNormalized
            val large = b.width * b.height * width * height > 5000f
            val count = if (large) 36 else 18
            val points = corners(source, b, 0.0, count).takeIf { it.size >= 3 }
                ?: corners(source, b, .15, count).takeIf { it.size >= 3 }
                ?: emptyList()
            Track(detection, points, points)
        }
        sourceId = id
        for (index in offset + 1 until frames.size)
            advance(frames[index - 1].gray, frames[index].gray)
        lastCatchupMs = (SystemClock.elapsedRealtimeNanos() - begin) / 1e6
        return true
    }

    @Synchronized fun boxes(): List<PostNmsDetection>? = tracks?.map { track ->
        val box = track.detection.boxNormalized
        val displacement = if (track.current.size >= 3) {
            val dx = track.current.indices.map { track.current[it].x - track.origin[it].x }
            val dy = track.current.indices.map { track.current[it].y - track.origin[it].y }
            val centerX = median(dx); val centerY = median(dy)
            val tolerance = max(2.0, .15 * min(box.width * width, box.height * height))
            val inliers = dx.indices.filter { hypot(dx[it] - centerX, dy[it] - centerY) <= tolerance }
            if (inliers.size >= 3 && inliers.size >= .6 * dx.size)
                Point(median(inliers.map { dx[it] }) / width,
                      median(inliers.map { dy[it] }) / height)
            else null
        } else null
        val x = (box.x + (displacement?.x ?: 0.0)).coerceIn(0.0, 1.0 - box.width).toFloat()
        val y = (box.y + (displacement?.y ?: 0.0)).coerceIn(0.0, 1.0 - box.height).toFloat()
        track.detection.copy(boxNormalized = BoundingBox(x, y, box.width, box.height))
    }

    /** Apply the same displacement to the post-NMS records and visible overlay. */
    fun displayResult(raw: DetectionResult, moved: List<PostNmsDetection>): DetectionResult {
        val adjusted = moved.map { detection ->
            val geometry = raw.modelInputGeometry
            val frameWidth = raw.frameWidth
            val frameHeight = raw.frameHeight
            if (geometry != null && frameWidth != null && frameHeight != null)
                detection.copy(boxModelPixels = QualityFeatureExtractor.modelBox(
                    detection.boxNormalized, frameWidth, frameHeight, geometry))
            else detection
        }
        val movedById = adjusted.associateBy { it.detectionId }
        val shiftedPeople = raw.persons.map { person ->
            val after = movedById[person.personId]?.boxNormalized
            val personBox = after ?: person.personBox
            val ppe = person.ppeDetections.map { item ->
                val match = adjusted.firstOrNull { candidate ->
                    candidate.associatedPersonId == person.personId &&
                        candidate.className == when (item.ppeType.name) {
                            "HELMET" -> "helmet"
                            "SAFETY_VEST" -> "safety_vest"
                            "GLOVES" -> "gloves"
                            else -> "safety_boots"
                        } && kotlin.math.abs(candidate.confidence - item.confidence) < 0.0001f
                }
                item.copy(boundingBox = match?.boxNormalized ?: item.boundingBox)
            }
            person.copy(personBox = personBox, ppeDetections = ppe)
        }
        return raw.copy(persons = shiftedPeople, postNmsDetections = adjusted)
    }

    private fun corners(gray: Mat, box: BoundingBox, margin: Double, limit: Int): List<Point> {
        val x1 = ((box.x - box.width * margin) * width).coerceIn(0.0, width.toDouble())
        val y1 = ((box.y - box.height * margin) * height).coerceIn(0.0, height.toDouble())
        val x2 = ((box.x + box.width * (1 + margin)) * width).coerceIn(0.0, width.toDouble())
        val y2 = ((box.y + box.height * (1 + margin)) * height).coerceIn(0.0, height.toDouble())
        if (x2 - x1 < 2 || y2 - y1 < 2) return emptyList()
        val mask = Mat.zeros(gray.size(), CvType.CV_8UC1)
        val output = MatOfPoint()
        return try {
            Imgproc.rectangle(mask, Point(x1, y1), Point(x2, y2), Scalar(255.0), -1)
            Imgproc.goodFeaturesToTrack(gray, output, limit, .01, 2.0, mask)
            output.toArray().toList()
        } finally { mask.release(); output.release() }
    }

    private fun advance(before: Mat, after: Mat) {
        val active = tracks.orEmpty().filter { it.current.size >= 3 }
        if (active.isEmpty()) return
        val all = active.flatMap { it.current }
        val input = MatOfPoint2f(*all.toTypedArray())
        val forward = MatOfPoint2f(); val backward = MatOfPoint2f()
        val goodForward = MatOfByte(); val goodBackward = MatOfByte()
        val forwardError = MatOfFloat(); val backwardError = MatOfFloat()
        try {
            Video.calcOpticalFlowPyrLK(before, after, input, forward, goodForward,
                forwardError, Size(15.0, 15.0), 2)
            Video.calcOpticalFlowPyrLK(after, before, forward, backward, goodBackward,
                backwardError, Size(15.0, 15.0), 2)
            val moved = forward.toArray(); val returned = backward.toArray()
            val a = goodForward.toArray(); val b = goodBackward.toArray()
            if (moved.size != all.size || returned.size != all.size ||
                a.size != all.size || b.size != all.size) { active.forEach { it.current = emptyList() }; return }
            var offset = 0
            for (track in active) {
                val oldLength = track.current.size
                val keep = (offset until offset + oldLength).filter { i ->
                    a[i].toInt() != 0 && b[i].toInt() != 0 &&
                        moved[i].x.isFinite() && moved[i].y.isFinite() &&
                        returned[i].x.isFinite() && returned[i].y.isFinite() &&
                        hypot(returned[i].x - all[i].x, returned[i].y - all[i].y) <= 1.5
                }
                track.origin = keep.map { track.origin[it - offset] }
                track.current = keep.map { moved[it] }
                offset += oldLength
            }
        } finally {
            input.release(); forward.release(); backward.release()
            goodForward.release(); goodBackward.release()
            forwardError.release(); backwardError.release()
        }
    }

    private fun grayOriented(proxy: ImageProxy): Mat {
        val raw = proxy.toBitmap()
        val rotation = proxy.imageInfo.rotationDegrees
        val bitmap: Bitmap = if (rotation == 0) raw else {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also { raw.recycle() }
        }
        val rgba = Mat(); val gray = Mat(); val small = Mat()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.resize(gray, small, Size(540.0, 540.0 * bitmap.height / bitmap.width),
                0.0, 0.0, Imgproc.INTER_AREA)
            return small
        } finally { bitmap.recycle(); rgba.release(); gray.release() }
    }

    private fun median(values: List<Double>): Double = values.sorted()[values.size / 2]
}
