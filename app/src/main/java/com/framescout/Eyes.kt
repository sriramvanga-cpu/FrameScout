package com.framescout

import android.content.res.AssetManager
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import java.nio.FloatBuffer

/** Runs the models on the phone. Slow, so only for a background thread, and always the same one. */
class Eyes(private val assets: AssetManager, private val onFail: () -> Unit) {
    private var models = emptyList<CompiledModel>()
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
        val seen = Seen(gaze, things, faces, findSun(picture))
        Log.i(TAG, "Inputs ${prepared - start} ms, gaze ${gazeDone - prepared} ms, things ${thingsDone - gazeDone} ms, " +
            "faces ${facesDone - thingsDone} ms, sun ${SystemClock.elapsedRealtime() - facesDone} ms")
        seen
    }

    // Two threads, because mid-range phones have two fast cores and waiting for a slow one costs more.
    // LiteRT's older Interpreter would keep its fast code (XNNPACK) on one thread, whatever number it is given.
    private fun load(name: String) = CompiledModel.create(assets, name, CompiledModel.Options(Accelerator.CPU).apply {
        cpuOptions = CompiledModel.CpuOptions(numThreads = 2)
    })

    private fun run(model: CompiledModel, input: FloatBuffer): List<FloatArray> {
        val into = model.createInputBuffers()
        val out = model.createOutputBuffers()
        into[0].writeFloat(FloatArray(input.remaining()).also { input.get(it) })
        model.run(into, out)
        return out.map { it.readFloat() }.also { (into + out).forEach { it.close() } }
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
