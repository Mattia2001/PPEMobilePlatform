package it.polito.ppemobile.inference

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.min
import kotlin.math.roundToInt

internal data class Letterbox(
    val bitmap: Bitmap,
    val scale: Float,
    val paddingX: Float,
    val paddingY: Float
)

internal fun normalizedRightAngle(rotationDegrees: Int): Int {
    val rotation = ((rotationDegrees % 360) + 360) % 360
    require(rotation % 90 == 0) { "CameraX rotation must be a multiple of 90 degrees" }
    return rotation
}

/** Draws the oriented frame directly into model resolution, without a full-size rotated bitmap. */
internal fun createOrientedLetterbox(source: Bitmap, inputSize: Int, rotationDegrees: Int): Letterbox {
    val rotation = normalizedRightAngle(rotationDegrees)
    val orientedWidth = if (rotation % 180 == 0) source.width else source.height
    val orientedHeight = if (rotation % 180 == 0) source.height else source.width
    val scale = min(inputSize / orientedWidth.toFloat(), inputSize / orientedHeight.toFloat())
    val scaledWidth = (orientedWidth * scale).roundToInt().coerceIn(1, inputSize)
    val scaledHeight = (orientedHeight * scale).roundToInt().coerceIn(1, inputSize)
    val paddingX = (inputSize - scaledWidth) / 2f
    val paddingY = (inputSize - scaledHeight) / 2f

    val destination = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(destination)
    canvas.drawColor(Color.rgb(114, 114, 114))
    val saved = canvas.save()
    canvas.clipRect(paddingX, paddingY, paddingX + scaledWidth, paddingY + scaledHeight)
    canvas.translate(paddingX + scaledWidth / 2f, paddingY + scaledHeight / 2f)
    canvas.scale(scaledWidth / orientedWidth.toFloat(), scaledHeight / orientedHeight.toFloat())
    canvas.rotate(rotation.toFloat())
    canvas.translate(-source.width / 2f, -source.height / 2f)
    canvas.drawBitmap(source, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    canvas.restoreToCount(saved)
    return Letterbox(destination, scale, paddingX, paddingY)
}
