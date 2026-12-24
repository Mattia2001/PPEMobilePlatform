package it.polito.ppemobile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.inference.writeRgbNchw
import it.polito.ppemobile.remote.compressBitmapJpeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class ColorGoldenImageTest {
    @Test fun bulkNchwWriteMatchesTheOriginalPixelByPixelLayout() {
        val pixels = IntArray(257) { index ->
            Color.argb(255, index * 37 and 255, index * 59 and 255, index * 83 and 255)
        }
        val actual = ByteBuffer.allocateDirect(pixels.size * 3 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        val expected = ByteBuffer.allocateDirect(actual.capacity()).order(ByteOrder.nativeOrder())
        for (pixel in pixels) expected.putFloat(Color.red(pixel) / 255f)
        for (pixel in pixels) expected.putFloat(Color.green(pixel) / 255f)
        for (pixel in pixels) expected.putFloat(Color.blue(pixel) / 255f)
        expected.rewind()
        val staging = FloatArray(pixels.size * 3)
        writeRgbNchw(pixels, actual, staging)
        repeat(staging.size) {
            assertEquals("tensor element $it", expected.float, actual.float, 0f)
        }
    }

    @Test fun androidJpegAndLocalNchwKeepRedGreenBlueInOrder() {
        val bitmap = Bitmap.createBitmap(96, 32, Bitmap.Config.ARGB_8888)
        for (x in 0 until 96) for (y in 0 until 32) {
            bitmap.setPixel(x, y, when {
                x < 32 -> Color.RED
                x < 64 -> Color.GREEN
                else -> Color.BLUE
            })
        }
        val bytes = compressBitmapJpeg(bitmap, 100)
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        fun near(actual: Int, expected: Int) = assertTrue("$actual differs from $expected", kotlin.math.abs(actual - expected) <= 5)
        near(Color.red(decoded.getPixel(16, 16)), 255)
        near(Color.blue(decoded.getPixel(16, 16)), 0)
        near(Color.green(decoded.getPixel(48, 16)), 255)
        near(Color.blue(decoded.getPixel(80, 16)), 255)
        near(Color.red(decoded.getPixel(80, 16)), 0)

        val tensor = ByteBuffer.allocateDirect(3 * 3 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        writeRgbNchw(intArrayOf(Color.RED, Color.GREEN, Color.BLUE), tensor)
        for (expected in floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)) {
            assertEquals(expected, tensor.float, 0.00001f)
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.filesDir, "diagnostics").apply { mkdirs() }
        File(context.filesDir, "diagnostics/color_golden_android.jpg").writeBytes(bytes)
        decoded.recycle()
        bitmap.recycle()
    }
}
