package com.tharunbirla.intruderselfie

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

internal fun poseMatches(step: Int, depth: Float) = when (step) {
    0 -> abs(depth) < 0.12f
    1 -> depth > 0.18f
    2 -> depth < -0.18f
    else -> false
}

// MediaPipe estimates relative XYZ positions for 468 landmarks from a square RGB crop.
internal class FaceMesh(context: Context) : Closeable {
    private fun buffer(bytes: Int) = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
    private val model = context.assets.open("models/face_landmark.tflite").use {
        val bytes = it.readBytes()
        Interpreter(buffer(bytes.size).apply { put(bytes); rewind() })
    }
    private val input = buffer(192 * 192 * 3 * 4)
    private val outputs = (0 until model.outputTensorCount).associateWith {
        buffer(model.getOutputTensor(it).numBytes())
    }

    fun landmarks(crop: Bitmap, minLogit: Float = 1f): FloatArray? {
        val scaled = Bitmap.createScaledBitmap(crop, 192, 192, true)
        val pixels = IntArray(192 * 192)
        scaled.getPixels(pixels, 0, 192, 0, 0, 192, 192)
        input.rewind()
        pixels.forEach {
            input.putFloat(Color.red(it) / 255f)
            input.putFloat(Color.green(it) / 255f)
            input.putFloat(Color.blue(it) / 255f)
        }
        input.rewind()
        outputs.values.forEach { it.rewind() }
        model.runForMultipleInputsOutputs(arrayOf(input), outputs)
        val confidence = outputs.values.single { it.capacity() == 4 }.getFloat(0)
        if (!confidence.isFinite() || confidence < minLogit) return null
        val mesh = outputs.values.single { it.capacity() == 468 * 3 * 4 }
        return FloatArray(468 * 3) { mesh.getFloat(it * 4) }
    }

    override fun close() = model.close()
}
