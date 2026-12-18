package io.zer0.muse.desktoppet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.abs

internal object XiaomuSpriteFrames {
    private const val FRAME_EDGE = 384
    private const val MESH_DIVISIONS = 40

    private const val EYE_LEFT_X = 0.375f
    private const val EYE_RIGHT_X = 0.619f
    private const val EYES_Y = 0.473f
    private const val EYE_RADIUS_X = 0.105f
    private const val EYE_HEIGHT = 0.04f
    private const val BLINK_FALLOFF = 0.065f

    private const val PAW_X = 0.63f
    private const val PAW_Y = 0.755f
    private const val PAW_RADIUS_X = 0.16f
    private const val PAW_RADIUS_Y = 0.20f

    // Poses share the same square canvas so the overlay's touch and drag bounds stay stable.
    fun create(source: Bitmap): Map<PetPose, Bitmap> = try {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val bounds = RectF(0f, 0f, FRAME_EDGE.toFloat(), FRAME_EDGE.toFloat())
        PetPose.entries.associateWith { pose -> drawFrame(source, pose, bounds, paint) }
    } finally {
        source.recycle()
    }

    private fun drawFrame(source: Bitmap, pose: PetPose, bounds: RectF, paint: Paint): Bitmap {
        val geometry = when (pose) {
            PetPose.STAND -> Geometry()
            PetPose.BLINK -> Geometry(closeEyes = true)
            PetPose.WAVE_IN -> Geometry(tilt = -3f, pawX = -0.035f, pawY = -0.075f)
            PetPose.WAVE_OUT -> Geometry(tilt = 3f, pawX = 0.055f, pawY = -0.10f)
            PetPose.LISTEN -> Geometry(tilt = -7f)
            PetPose.IDEA -> Geometry(tilt = 5f, lift = 0.004f)
            PetPose.STRETCH -> Geometry(scaleX = 0.89f, scaleY = 0.98f)
            PetPose.TIPTOE -> Geometry(scaleY = 0.89f, lift = 0.045f)
        }
        val frame = Bitmap.createBitmap(FRAME_EDGE, FRAME_EDGE, Bitmap.Config.ARGB_8888)
        val center = FRAME_EDGE / 2f
        Canvas(frame).apply {
            translate(0f, -FRAME_EDGE * geometry.lift)
            rotate(geometry.tilt, center, center)
            scale(geometry.scaleX, geometry.scaleY, center, center)
            if (geometry.closeEyes || geometry.pawY != 0f) {
                drawBitmapMesh(source, MESH_DIVISIONS, MESH_DIVISIONS, vertices(geometry), 0, null, 0, paint)
            } else {
                drawBitmap(source, null, bounds, paint)
            }
        }
        return frame
    }

    private fun vertices(geometry: Geometry): FloatArray {
        val pointsPerSide = MESH_DIVISIONS + 1
        val vertices = FloatArray(pointsPerSide * pointsPerSide * 2)
        var index = 0
        for (row in 0..MESH_DIVISIONS) {
            val y = row.toFloat() / MESH_DIVISIONS
            for (column in 0..MESH_DIVISIONS) {
                val x = column.toFloat() / MESH_DIVISIONS
                val paw = influence(x - PAW_X, PAW_RADIUS_X) * influence(y - PAW_Y, PAW_RADIUS_Y)
                val blink = if (geometry.closeEyes) eyelidOffset(x, y) else 0f
                vertices[index++] = FRAME_EDGE * (x + geometry.pawX * paw)
                vertices[index++] = FRAME_EDGE * (y + geometry.pawY * paw + blink)
            }
        }
        return vertices
    }

    private fun eyelidOffset(x: Float, y: Float): Float {
        val eyeDistance = minOf(abs(x - EYE_LEFT_X), abs(x - EYE_RIGHT_X))
        val across = influence(eyeDistance, EYE_RADIUS_X)
        val line = y - EYES_Y
        val height = (1f - (abs(line) - EYE_HEIGHT) / BLINK_FALLOFF).coerceIn(0f, 1f)
        return -line * across * height * 0.90f
    }

    private fun influence(distance: Float, radius: Float): Float {
        val remaining = (1f - abs(distance) / radius).coerceAtLeast(0f)
        return remaining * remaining * (3f - 2f * remaining)
    }

    private data class Geometry(
        val tilt: Float = 0f,
        val lift: Float = 0f,
        val scaleX: Float = 0.94f,
        val scaleY: Float = 0.94f,
        val pawX: Float = 0f,
        val pawY: Float = 0f,
        val closeEyes: Boolean = false,
    )
}
