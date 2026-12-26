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
class Eyes(private val assets: AssetManager, private val onFail: () -> Unit) {
    private var models = emptyList<Interpreter>()
    private val attempts = Attempts {
        Log.e(TAG, "Models failed", it)
        close() // loaded afresh if there is a next time
        onFail()
    }

    /** What is in the upright [image], or null when the models fail. */
    fun look(image: ImageProxy): Seen? = attempts.next {
        if (models.isEmpty()) for (name in listOf("unisal_fp16", "yolox_tiny", "yunet_fp16")) models += load("$name.tflite")
        val start = SystemClock.elapsedRealtime()
        val bitmap = image.toBitmap()
        val picture = Picture(bitmap.width, bitmap.height, IntArray(bitmap.width * bitmap.height))
        bitmap.getPixels(picture.px, 0, picture.w, 0, 0, picture.w, picture.h)
        val inputs = listOf(gazeInput(picture), thingsInput(picture), facesInput(picture))
        val prepared = SystemClock.elapsedRealtime()
        val gaze = readGaze(run(models[0], inputs[0])[0])
        val gazeDone = SystemClock.elapsedRealtime()
        val things = readThings(run(models[1], inputs[1])[0], picture)
        val thingsDone = SystemClock.elapsedRealtime()
        val faces = readFaces(run(models[2], inputs[2]), picture)
        val facesDone = SystemClock.elapsedRealtime()
        val seen = Seen(gaze, things, faces, findSun(picture), picture.resized(THUMB_SIDE, THUMB_SIDE))
        Log.i(TAG, "Inputs ${prepared - start} ms, gaze ${gazeDone - prepared} ms, things ${thingsDone - gazeDone} ms, " +
            "faces ${facesDone - thingsDone} ms, sun ${SystemClock.elapsedRealtime() - facesDone} ms")
        seen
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

/** Gives up after two failures in a row. One alone can be a passing shortage of memory. */
class Attempts(private val onFail: (Throwable) -> Unit) {
    private var failures = 0

    fun <T> next(work: () -> T): T? {
        if (failures == 2) return null
        // Also catches a missing native library, so the camera works without the models.
        return runCatching(work).onSuccess { failures = 0 }.onFailure { failures++; onFail(it) }.getOrNull()
    }
}
