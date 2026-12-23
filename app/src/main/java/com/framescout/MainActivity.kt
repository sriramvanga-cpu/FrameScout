package com.framescout

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2

class MainActivity : ComponentActivity(), SensorEventListener {
    private lateinit var preview: PreviewView
    private lateinit var guide: GuideView
    private lateinit var hint: TextView
    private lateinit var shutter: View

    private val analysisThread = Executors.newSingleThreadExecutor()
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private var starting = false
    private var camera: Camera? = null
    private lateinit var photo: ImageCapture
    private lateinit var analysis: ImageAnalysis
    private var minZoom = 1f
    private var messageUntil = 0L
    @Volatile private var scout = Scout(Mode.SUBJECT)

    /** False while the lens is zooming or a photo is being taken, when the wide view is not on screen. */
    @Volatile private var scouting = false

    private val askForCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.main)
        preview = findViewById(R.id.preview)
        guide = findViewById(R.id.guide)
        hint = findViewById(R.id.hint)
        shutter = findViewById(R.id.shutter)
        preview.scaleType = PreviewView.ScaleType.FIT_CENTER
        shutter.setOnClickListener { takePhoto() }
        val modes = findViewById<RadioGroup>(R.id.modes)
        modes.setOnCheckedChangeListener { _, id ->
            scout = Scout(if (id == R.id.landscape) Mode.LANDSCAPE else Mode.SUBJECT)
        }
        if (resources.displayMetrics.run { widthPixels > heightPixels }) {
            (shutter.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.END or Gravity.CENTER_VERTICAL
            // Beside the picture, which is as tall as the screen when the phone is held sideways.
            modes.orientation = LinearLayout.VERTICAL
            (modes.layoutParams as FrameLayout.LayoutParams).run {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                bottomMargin = 0
            }
        }
        if (savedInstanceState == null && !hasCamera()) askForCamera.launch(Manifest.permission.CAMERA)
    }

    private fun hasCamera() =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onResume() {
        super.onResume()
        sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        if (hasCamera()) {
            hint.setOnClickListener(null)
            hint.isClickable = false
            if (!starting) startCamera()
        } else {
            say(R.string.need_camera)
            hint.setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                )
            }
        }
    }

    override fun onPause() {
        sensors.unregisterListener(this)
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisThread.shutdown()
    }

    private fun startCamera() {
        starting = true
        say(R.string.looking)
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                bind(future.get())
            } catch (e: Exception) {
                Log.e(TAG, "Camera start failed", e)
                starting = false // try again when the app is next opened
                say(R.string.camera_failed)
            }
        }, mainExecutor)
    }

    private fun bind(provider: ProcessCameraProvider) {
        // All three streams share 4:3, so a fraction of the analysed image is the same fraction of the photo.
        val fourByThree = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        val view = Preview.Builder().setResolutionSelector(fourByThree.build()).build()
        view.surfaceProvider = preview.surfaceProvider
        photo = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(fourByThree.build())
            .build()
        analysis = ImageAnalysis.Builder()
            .setOutputImageRotationEnabled(true)
            .setResolutionSelector(
                fourByThree.setResolutionStrategy(
                    ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                ).build()
            )
            .build()

        provider.unbindAll()
        val cam = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, view, photo, analysis)
        camera = cam
        val zoom = cam.cameraInfo.zoomState.value!!
        minZoom = zoom.minZoomRatio
        // shortcut: relies on the phone exposing its ultra-wide through zoom, pick the physical camera if real phones need it
        if (minZoom > 0.95f) say(R.string.no_ultra_wide, holdMs = 5000)

        analysis.setAnalyzer(analysisThread, ::analyse)
        goWide()
    }

    private fun analyse(image: ImageProxy) {
        val luma = image.use {
            if (!scouting) null
            else it.planes[0].run { toLuma(buffer, it.width, it.height, rowStride, pixelStride) }
        }
        val frame = luma?.let(scout::next)
        runOnUiThread { showGuide(frame, luma) }
    }

    private fun showGuide(frame: Frame?, luma: Luma?) {
        val cam = camera ?: return
        if (isDestroyed || !scouting) return
        // Turning from one landscape side to the other does not recreate the activity.
        display?.rotation?.let { photo.targetRotation = it; analysis.targetRotation = it }
        // CameraX resets zoom to 1x whenever the app leaves the screen.
        if (cam.cameraInfo.zoomState.value!!.zoomRatio > minZoom * 1.01f) return goWide()
        if (luma == null) return

        val limit = frame?.tolerance(guide.ready) ?: 0f
        val x = frame?.run { cx - 0.5f } ?: 0f
        val y = frame?.run { cy - 0.5f } ?: 0f
        val lined = frame != null && abs(x) <= limit && abs(y) <= limit
        val ready = lined && abs(guide.roll) <= if (guide.ready) 3 else 2
        if (ready && !guide.ready) guide.performHapticFeedback(HapticFeedbackConstants.CONFIRM)

        guide.sceneAspect = luma.w.toFloat() / luma.h
        guide.shotSize = frame?.size ?: minZoom
        guide.suggestion = frame
        guide.ready = ready
        guide.invalidate()

        if (SystemClock.elapsedRealtime() < messageUntil) return
        val turn = if (abs(x) <= limit) null else getString(if (x > 0) R.string.turn_right else R.string.turn_left)
        val tilt = if (abs(y) <= limit) null else getString(if (y > 0) R.string.tilt_down else R.string.tilt_up)
        say(
            when {
                frame == null -> getString(R.string.looking)
                turn != null && tilt != null -> getString(R.string.both_moves, turn, tilt)
                turn != null || tilt != null -> turn ?: tilt!!
                !ready -> getString(if (guide.roll > 0) R.string.rotate_clockwise else R.string.rotate_counterclockwise)
                else -> getString(R.string.ready)
            }
        )
    }

    private fun takePhoto() {
        if (!scouting) return
        val zoom = (minZoom / guide.shotSize.let { if (it == 0f) minZoom else it })
            .coerceAtMost(camera!!.cameraInfo.zoomState.value!!.maxZoomRatio)
        pauseScouting()
        say(R.string.saving)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED // a rotation now would discard the photo
        zoomTo(zoom) { zoomed ->
            if (!zoomed) return@zoomTo finishPhoto(R.string.save_failed)
            val details = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "FrameScout_${System.currentTimeMillis()}")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/FrameScout")
            }
            val output = ImageCapture.OutputFileOptions
                .Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, details)
                .build()
            photo.takePicture(output, mainExecutor, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(results: ImageCapture.OutputFileResults) = finishPhoto(R.string.saved)
                override fun onError(e: ImageCaptureException) {
                    Log.e(TAG, "Photo failed", e)
                    finishPhoto(R.string.save_failed)
                }
            })
        }
    }

    private fun finishPhoto(message: Int) {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        say(message, holdMs = 2000)
        goWide()
    }

    private fun goWide() {
        pauseScouting()
        zoomTo(minZoom) {
            scouting = true // if the zoom failed, showGuide tries again on the next image
            shutter.isEnabled = true
        }
    }

    private fun pauseScouting() {
        scouting = false
        shutter.isEnabled = false
        guide.shotSize = 0f
        guide.suggestion = null
        guide.ready = false
        guide.invalidate()
    }

    private fun zoomTo(ratio: Float, then: (Boolean) -> Unit) {
        val future = camera!!.cameraControl.setZoomRatio(ratio)
        future.addListener({
            val worked = runCatching { future.get() }.onFailure { Log.w(TAG, "Zoom to $ratio failed", it) }.isSuccess
            then(worked)
        }, mainExecutor)
    }

    private fun say(message: Int, holdMs: Long = 0) {
        messageUntil = SystemClock.elapsedRealtime() + holdMs
        say(getString(message))
    }

    private fun say(text: String) {
        if (hint.text.toString() != text) hint.text = text // setting it again would repeat it in screen readers
    }

    override fun onSensorChanged(event: SensorEvent) {
        val (gx, gy, gz) = event.values
        // Pointing nearly straight up or down, "level" has no meaning.
        guide.roll = if (abs(gz) > 8) 0f else {
            val degrees = Math.toDegrees(atan2(gx, gy).toDouble()).toFloat() - 90 * (display?.rotation ?: 0)
            Math.IEEEremainder(degrees.toDouble(), 360.0).toFloat()
        }
        guide.invalidate()
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}

    private companion object {
        const val TAG = "FrameScout"
    }
}
