package it.polito.ppemobile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.inference.createOrientedLetterbox
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Compares the fused transform with the exact former rotate-then-letterbox pipeline. */
@RunWith(AndroidJUnit4::class)
class RotationLetterboxTest {
    private fun oldLetterbox(source: Bitmap, inputSize: Int, degrees: Int): Bitmap {
        val oriented = if (degrees == 0) source else Bitmap.createBitmap(
            source, 0, 0, source.width, source.height,
            Matrix().apply { postRotate(degrees.toFloat()) }, true
        )
        try {
            val scale = min(inputSize / oriented.width.toFloat(), inputSize / oriented.height.toFloat())
            val width = (oriented.width * scale).roundToInt().coerceIn(1, inputSize)
            val height = (oriented.height * scale).roundToInt().coerceIn(1, inputSize)
            val paddingX = (inputSize - width) / 2f
            val paddingY = (inputSize - height) / 2f
            return Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888).also { result ->
                Canvas(result).apply {
                    drawColor(Color.rgb(114, 114, 114))
                    drawBitmap(oriented, null, RectF(paddingX, paddingY,
                        paddingX + width, paddingY + height),
                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                }
            }
        } finally {
            if (oriented !== source) oriented.recycle()
        }
    }

    @Test fun fusedRotationMatchesReferenceGeometryAndColors() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val photo = instrumentation.context.assets.open(
            "samples/640/images/sh17__pexels-photo-9870145.jpeg"
        ).use { BitmapFactory.decodeStream(it) }
        val source = Bitmap.createScaledBitmap(photo, 1080, 1920, true)
        photo.recycle()
        val results = JSONArray()
        try {
            for (size in listOf(640, 960)) for (angle in listOf(0, 90, 180, 270)) {
                val old = oldLetterbox(source, size, angle)
                val fused = createOrientedLetterbox(source, size, angle)
                try {
                    val expected = IntArray(size * size)
                    val actual = IntArray(size * size)
                    old.getPixels(expected, 0, size, 0, 0, size, size)
                    fused.bitmap.getPixels(actual, 0, size, 0, 0, size, size)
                    var totalDifference = 0L
                    var largeDifferencePixels = 0
                    for (index in expected.indices) {
                        val difference = abs(Color.red(expected[index]) - Color.red(actual[index])) +
                            abs(Color.green(expected[index]) - Color.green(actual[index])) +
                            abs(Color.blue(expected[index]) - Color.blue(actual[index]))
                        totalDifference += difference
                        if (difference > 60) largeDifferencePixels++
                    }
                    val meanDifferencePerChannel = totalDifference.toDouble() / (actual.size * 3)
                    val largeDifferenceFraction = largeDifferencePixels.toDouble() / actual.size
                    assertTrue("wrong geometry/color at $size/$angle: mean=$meanDifferencePerChannel",
                        meanDifferencePerChannel < 8.0)
                    assertTrue("large color discrepancy at $size/$angle: fraction=$largeDifferenceFraction",
                        largeDifferenceFraction < 0.05)
                    results.put(JSONObject().put("inputSize", size).put("rotationDegrees", angle)
                        .put("meanAbsRgb", meanDifferencePerChannel)
                        .put("pixelsWithRgbSumDifferenceOver60", largeDifferenceFraction))
                } finally {
                    old.recycle()
                    fused.bitmap.recycle()
                }
            }
            val oldTimes = mutableListOf<Double>()
            val fusedTimes = mutableListOf<Double>()
            repeat(20) { index ->
                val oldStart = SystemClock.elapsedRealtimeNanos()
                oldLetterbox(source, 640, 90).recycle()
                val oldEnd = SystemClock.elapsedRealtimeNanos()
                createOrientedLetterbox(source, 640, 90).bitmap.recycle()
                val fusedEnd = SystemClock.elapsedRealtimeNanos()
                if (index >= 3) {
                    oldTimes += (oldEnd - oldStart) / 1_000_000.0
                    fusedTimes += (fusedEnd - oldEnd) / 1_000_000.0
                }
            }
            fun median(values: List<Double>) = values.sorted()[values.size / 2]
            val report = JSONObject().put("comparisons", results)
                .put("oldGeometryMedianMs", median(oldTimes))
                .put("fusedGeometryMedianMs", median(fusedTimes))
            File(context.filesDir, "diagnostics").mkdirs()
            File(context.filesDir, "diagnostics/rotation_letterbox.json").writeText(report.toString(2))
            assertEquals(8, results.length())
        } finally {
            source.recycle()
        }
    }
}
