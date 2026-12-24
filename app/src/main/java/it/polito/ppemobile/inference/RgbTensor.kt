package it.polito.ppemobile.inference

import android.graphics.Color
import java.nio.ByteBuffer

/** LiteRT export input: R, G and B planes of normalized NCHW float32 values. */
internal fun writeRgbNchw(pixels: IntArray, destination: ByteBuffer) {
    writeRgbNchw(pixels, destination, FloatArray(pixels.size * 3))
}

/** Reuses a heap staging array, then transfers the NCHW tensor in one bulk write. */
internal fun writeRgbNchw(pixels: IntArray, destination: ByteBuffer, staging: FloatArray) {
    require(destination.capacity() >= pixels.size * 3 * Float.SIZE_BYTES)
    require(staging.size == pixels.size * 3)
    val plane = pixels.size
    for (index in pixels.indices) {
        val pixel = pixels[index]
        staging[index] = Color.red(pixel) / 255f
        staging[plane + index] = Color.green(pixel) / 255f
        staging[2 * plane + index] = Color.blue(pixel) / 255f
    }
    destination.clear()
    destination.asFloatBuffer().put(staging)
    destination.rewind()
}
