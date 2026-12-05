package com.alic.ai.face

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.sqrt

/** Runs the on-device MobileFaceNet model (assets/mobilefacenet.tflite) and returns an L2-normalized embedding. */
object FaceEmbedder {
    const val DIM = 128
    private const val MODEL = "mobilefacenet.tflite"
    private const val SIZE = 112
    private var ip: Interpreter? = null

    private fun interpreter(ctx: Context): Interpreter {
        ip?.let { return it }
        val afd = ctx.assets.openFd(MODEL)
        val map = FileInputStream(afd.fileDescriptor).channel
            .map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
        return Interpreter(map, Interpreter.Options().setNumThreads(2)).also { ip = it }
    }

    /** [face] must be a cropped face. Returns null if the model does not match the expected shape. */
    @Synchronized
    fun embed(ctx: Context, face: Bitmap): FloatArray? {
        val model = interpreter(ctx)
        val inShape = model.getInputTensor(0).shape()
        if (inShape.size != 4 || inShape[1] != SIZE || inShape[2] != SIZE || inShape[3] != 3) return null
        val outDim = model.getOutputTensor(0).shape()[1]
        if (outDim != DIM) return null

        val scaled = Bitmap.createScaledBitmap(face, SIZE, SIZE, true)
        val px = IntArray(SIZE * SIZE)
        scaled.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE)
        val input = ByteBuffer.allocateDirect(4 * SIZE * SIZE * 3).order(ByteOrder.nativeOrder())
        for (p in px) {
            input.putFloat(((p shr 16 and 0xFF) - 127.5f) / 128f)
            input.putFloat(((p shr 8 and 0xFF) - 127.5f) / 128f)
            input.putFloat(((p and 0xFF) - 127.5f) / 128f)
        }
        input.rewind()

        val out = Array(1) { FloatArray(DIM) }
        model.run(input, out)
        val raw = out[0]
        var norm = 0f
        for (x in raw) norm += x * x
        norm = sqrt(norm)
        if (norm == 0f) return null
        return FloatArray(DIM) { raw[it] / norm }
    }
}
