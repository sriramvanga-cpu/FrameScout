package com.framescout

import android.content.res.AssetManager
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.FloatBuffer
import java.nio.channels.FileChannel

/** Runs the models on the phone. Slow, so only for a background thread, and always the same one. */
class Eyes(private val assets: AssetManager) {
    private var models = emptyList<Interpreter>()
    private var broken = false

    /** What is in the upright [image], or null when the models do not work on this phone. */
    fun look(image: ImageProxy): Seen? {
        if (broken) return null
        // Also catches a missing native library, so the camera works without the models.
        return runCatching {
            if (models.isEmpty()) for (name in listOf("unisal_fp16", "yolox_tiny", "yunet_fp16")) models += load("$name.tflite")
            val start = SystemClock.elapsedRealtime()
            val bitmap = image.toBitmap()
            val picture = Picture(bitmap.width, bitmap.height, IntArray(bitmap.width * bitmap.height))
            bitmap.getPixels(picture.px, 0, picture.w, 0, 0, picture.w, picture.h)
            val gaze = readGaze(run(models[0], gazeInput(picture))[0])
            val gazeDone = SystemClock.elapsedRealtime()
            val things = readThings(run(models[1], thingsInput(picture))[0], picture)
            val thingsDone = SystemClock.elapsedRealtime()
            val faces = readFaces(run(models[2], facesInput(picture)), picture)
            Log.i(TAG, "Gaze ${gazeDone - start} ms, things ${thingsDone - gazeDone} ms, faces ${SystemClock.elapsedRealtime() - thingsDone} ms")
            Seen(gaze, things, faces, findSun(picture), picture.resized(THUMB_SIDE, THUMB_SIDE))
        }.onFailure {
            Log.e(TAG, "Models failed", it)
            broken = true
            close()
        }.getOrNull()
    }

    private fun load(name: String): Interpreter {
        val file = assets.openFd(name).use {
            FileInputStream(it.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, it.startOffset, it.declaredLength)
        }
        // XNNPACK refused two of these models on a Pixel 8a, and on a Mac it made UniSal slower and take 800 MB.
        // Two threads, because mid-range phones have two fast cores and waiting for a slow one costs more.
        return Interpreter(file, Interpreter.Options().setUseXNNPACK(false).setNumThreads(2))
    }

    private fun run(model: Interpreter, input: FloatBuffer): List<FloatArray> {
        val outputs = List(model.outputTensorCount) { FloatBuffer.allocate(model.getOutputTensor(it).numElements()) }
        model.runForMultipleInputsOutputs(arrayOf(input), outputs.indices.associateWith { outputs[it] })
        return outputs.map { it.array() }
    }

    fun close() {
        models.forEach { it.close() }
        models = emptyList()
    }

    private companion object {
        const val TAG = "FrameScout"
    }
}
