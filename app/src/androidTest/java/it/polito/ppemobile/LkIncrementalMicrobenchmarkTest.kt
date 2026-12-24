package it.polito.ppemobile

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import java.io.File
import kotlin.math.ceil

/** Diagnostic-only OpenCV CPU timing. No production route or camera is changed. */
class LkIncrementalMicrobenchmarkTest {
    private fun now() = SystemClock.elapsedRealtimeNanos()
    private fun elapsedMs(start: Long) = (now() - start) / 1e6

    private fun stats(values: List<Double>): JSONObject {
        val sorted = values.sorted()
        val p95 = (ceil(sorted.size * .95).toInt() - 1).coerceIn(0, sorted.lastIndex)
        val p99 = (ceil(sorted.size * .99).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return JSONObject().put("count", sorted.size)
            .put("medianMs", sorted[sorted.size / 2])
            .put("p95Ms", sorted[p95]).put("p99Ms", sorted[p99])
            .put("maxMs", sorted.last())
    }

    private fun gridPoints(): MatOfPoint2f {
        val boxes = listOf(
            intArrayOf(100, 100, 330, 760), // person-sized region
            intArrayOf(150, 130, 250, 240), // helmet
            intArrayOf(140, 270, 295, 480), // vest
            intArrayOf(115, 440, 155, 485)  // small glove
        )
        val points = mutableListOf<Point>()
        for (box in boxes) {
            for (j in 1..4) for (i in 1..5) {
                points += Point(box[0] + (box[2] - box[0]) * i / 6.0,
                                box[1] + (box[3] - box[1]) * j / 5.0)
            }
        }
        return MatOfPoint2f(*points.toTypedArray())
    }

    private fun lkStep(a: Mat, b: Mat, points: MatOfPoint2f): MatOfPoint2f {
        val next = MatOfPoint2f()
        val back = MatOfPoint2f()
        val forwardStatus = MatOfByte()
        val backwardStatus = MatOfByte()
        val forwardError = MatOfFloat()
        val backwardError = MatOfFloat()
        try {
            Video.calcOpticalFlowPyrLK(a, b, points, next, forwardStatus, forwardError,
                Size(15.0, 15.0), 2)
            Video.calcOpticalFlowPyrLK(b, a, next, back, backwardStatus, backwardError,
                Size(15.0, 15.0), 2)
            val old = points.toArray()
            val moved = next.toArray()
            val returned = back.toArray()
            val firstOk = forwardStatus.toArray()
            val secondOk = backwardStatus.toArray()
            val survivors = old.indices.filter { index ->
                firstOk[index].toInt() != 0 && secondOk[index].toInt() != 0 &&
                    kotlin.math.hypot(returned[index].x - old[index].x,
                                      returned[index].y - old[index].y) <= 1.5
            }.map { moved[it] }
            return MatOfPoint2f(*survivors.toTypedArray())
        } finally {
            next.release(); back.release(); forwardStatus.release(); backwardStatus.release()
            forwardError.release(); backwardError.release()
        }
    }

    @Test fun benchmarkGrayAndBatchedLk() {
        assertTrue("OpenCV native initialization failed", OpenCVLoader.initLocal())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bigColor = Mat(1920, 1080, CvType.CV_8UC4)
        val resized = Mat()
        val gray = Mat()
        val base = Mat(960, 540, CvType.CV_8UC1)
        val frames = mutableListOf<Mat>()
        try {
            Core.randu(bigColor, 0.0, 255.0)
            val conversion = mutableListOf<Double>()
            repeat(110) { iteration ->
                val start = now()
                Imgproc.resize(bigColor, resized, Size(540.0, 960.0), 0.0, 0.0, Imgproc.INTER_AREA)
                Imgproc.cvtColor(resized, gray, Imgproc.COLOR_RGBA2GRAY)
                if (iteration >= 10) conversion += elapsedMs(start)
            }
            Core.randu(base, 0.0, 255.0)
            repeat(10) { index ->
                val transform = Mat.eye(2, 3, CvType.CV_32F)
                transform.put(0, 2, index.toDouble())
                transform.put(1, 2, (index / 2.0))
                val frame = Mat()
                Imgproc.warpAffine(base, frame, transform, base.size())
                frames += frame
                transform.release()
            }
            val tick = mutableListOf<Double>()
            val catchup = mutableListOf<Double>()
            repeat(110) { iteration ->
                val points = gridPoints()
                val start = now()
                val next = lkStep(frames[0], frames[1], points)
                val ms = elapsedMs(start)
                if (iteration >= 10) tick += ms
                next.release(); points.release()
            }
            repeat(60) { iteration ->
                var points = gridPoints()
                val start = now()
                for (index in 0 until 9) {
                    val next = lkStep(frames[index], frames[index + 1], points)
                    points.release()
                    points = next
                }
                val ms = elapsedMs(start)
                if (iteration >= 10) catchup += ms
                assertTrue("Too few surviving points", points.rows() >= 3)
                points.release()
            }
            val report = JSONObject()
                .put("purpose", "diagnostic_only_not_camera_or_end_to_end")
                .put("opencvVersion", Core.VERSION)
                .put("deviceModel", android.os.Build.MODEL)
                .put("socModel", android.os.Build.SOC_MODEL)
                .put("frameGrayShape", JSONArray(listOf(960, 540)))
                .put("boxCount", 4).put("initialPoints", 80)
                .put("forwardBackward", true)
                .put("note", "synthetic textured frames; native Java OpenCV API; excludes camera and network")
                .put("resizeAndGray", stats(conversion))
                .put("lkOneTransition", stats(tick))
                .put("lkCatchupNineTransitions", stats(catchup))
            val output = File(context.getExternalFilesDir(null), "lk_incremental_microbenchmark.json")
            output.writeText(report.toString(2))
            Log.i("PPE-LK-BENCH", "RESULT ${report}")
            Log.i("PPE-LK-BENCH", "OUTPUT ${output.absolutePath}")
        } finally {
            frames.forEach { it.release() }
            base.release(); gray.release(); resized.release(); bigColor.release()
        }
    }
}
