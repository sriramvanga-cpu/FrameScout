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
import android.hardware.camera2.CameraCharacteristics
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
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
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
import kotlin.math.max

class MainActivity : ComponentActivity(), SensorEventListener {
    private lateinit var preview: PreviewView
    private lateinit var guide: GuideView
    private lateinit var hint: TextView
    private lateinit var shutter: View
    private lateinit var modes: RadioGroup
    private lateinit var zooms: RadioGroup

    private val analysisThread = Executors.newSingleThreadExecutor()
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private var starting = false
    private var camera: Camera? = null
    private lateinit var photo: ImageCapture
    private lateinit var analysis: ImageAnalysis
    private lateinit var cameras: ProcessCameraProvider
    private lateinit var view: Preview
    private var lens: CameraSelector? = null // the one in use
    private var wideLens = CameraSelector.DEFAULT_BACK_CAMERA
    private var wideRatio = 1f // the zoom to set on [wideLens] for the wide view
    private var widest = 1f // what the wide view comes to, as a zoom of the main camera
    private var messageUntil = 0L

    /** The closer zooms this phone offers beyond its widest view, and the chosen one; 0 is the wide view. */
    private var closer = emptyList<Float>()
    private var zoom = 0f
    private var zoomRequests = 0
    private var longReach = 0.7f // half the longer side of the 1x view, one metre away
    @Volatile private var scout = Scout(Mode.SUBJECT, emptyList())

    /** True while the wide view is on screen, and not while zooming or taking a photo. */
    @Volatile private var scouting = false
    private var aiming = false // the same for a closer view

    private var taking = false
    private var startOverLater = false // switching cameras now would lose the photo being taken

    private var rotation: FloatArray? = null
    private var lastRotation: FloatArray? = null // at the previous image
    private var picked = emptyList<Frame>()
    private var targets = emptyList<FloatArray>() // room directions of [picked]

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
        modes = findViewById(R.id.modes)
        zooms = findViewById(R.id.zooms)
        modes.setOnCheckedChangeListener { _, _ -> startOver() }
        zooms.setOnCheckedChangeListener { _, id ->
            showZoom(if (id == R.id.one) 1f else if (id == R.id.two) 2f else 0f)
        }
        if (resources.displayMetrics.run { widthPixels > heightPixels }) {
            (shutter.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.END or Gravity.CENTER_VERTICAL
            // Beside the picture, which is as tall as the screen when the phone is held sideways.
            for ((group, edge) in listOf(modes to Gravity.TOP, zooms to Gravity.BOTTOM)) {
                group.orientation = LinearLayout.VERTICAL
                group.layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.START or edge)
            }
            // Long hints wrap instead of running under the switches.
            (hint.layoutParams as FrameLayout.LayoutParams).run {
                val space = (140 * resources.displayMetrics.density).toInt()
                marginStart = space
                marginEnd = space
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
        // The game version ignores the compass, which jumps near metal.
        (sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR))
            ?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        // The camera is back at 1x and the motion sensor may count from a new direction.
        if (taking) startOverLater = true else if (camera != null) startOver()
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
        rotation = null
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
        view = Preview.Builder().setResolutionSelector(fourByThree.build()).build()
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

        cameras = provider
        val main = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
        val range = main.zoomState.value!!
        fun start(wide: CameraSelector, ratio: Float, comesTo: Float) {
            wideLens = wide
            wideRatio = ratio
            widest = comesTo
            closer = listOf(1f, 2f).filter { it <= range.maxZoomRatio && widest / it <= 0.85f }
            findViewById<View>(R.id.one).visibility = if (1f in closer) View.VISIBLE else View.GONE
            findViewById<View>(R.id.two).visibility = if (2f in closer) View.VISIBLE else View.GONE
            zooms.visibility = View.VISIBLE
            lens = null // the streams are new, so they need connecting even to the same camera
            use(wide)
        }
        // Some phones report nonsense here; every real main camera is inside this range.
        val mainReach = longReach(main)?.takeIf { it in 0.4f..1.1f }
        if (mainReach != null) longReach = mainReach
        // Where zoom does not reach the ultra-wide lens, the phone may offer it as a camera of its own.
        val separate = if (mainReach == null || range.minZoomRatio <= 0.95f) null
        else provider.availableCameraInfos.filter { it.lensFacing == CameraSelector.LENS_FACING_BACK }
            .mapNotNull { info -> longReach(info)?.let { info.cameraSelector to mainReach / it } }
            .filter { (_, comesTo) -> comesTo in 0.35f..0.85f }
            .minByOrNull { it.second }
        analysis.setAnalyzer(analysisThread, ::analyse)
        val opened = separate != null && runCatching { start(separate.first, 1f, separate.second) }
            .onFailure { Log.w(TAG, "Ultra-wide camera did not open", it) }.isSuccess
        if (!opened) start(CameraSelector.DEFAULT_BACK_CAMERA, range.minZoomRatio, range.minZoomRatio)
        startOver()
        if (widest > 0.95f) say(R.string.no_ultra_wide, holdMs = 5000)
    }

    /** Half the longer side of what a camera sees one metre away, at its own 1x. */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun longReach(info: CameraInfo): Float? {
        val facts = info.cameraCharacteristics
        val focal = facts?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val sensor = facts?.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        return if (focal == null || sensor == null) null else max(sensor.width, sensor.height) / 2 / focal
    }

    private fun use(wanted: CameraSelector) {
        if (wanted == lens) return
        cameras.unbindAll()
        lens = null // stays so if the next line fails, so the next try starts afresh
        camera = cameras.bindToLifecycle(this, wanted, view, photo, analysis)
        lens = wanted
    }

    /** Back to the wide view to find a new frame. */
    private fun startOver() {
        scout = Scout(if (modes.checkedRadioButtonId == R.id.landscape) Mode.LANDSCAPE else Mode.SUBJECT, closer.map { widest / it })
        picked = emptyList()
        targets = emptyList()
        if (camera == null) return
        if (zoom == 0f) showZoom(0f) else zooms.check(R.id.wide)
    }

    private fun analyse(image: ImageProxy) {
        val luma = image.use {
            if (!scouting) null
            else it.planes[0].run { toLuma(buffer, it.width, it.height, rowStride, pixelStride) }
        }
        val current = scout
        val frame = luma?.let(current::next)
        val picks = current.picked
        runOnUiThread { if (current === scout) showScouting(frame, picks, luma) }
    }

    private fun turns() = display?.rotation ?: 0

    private fun reach() = guide.sceneAspect.let {
        if (it < 1) Reach(longReach * it, longReach) else Reach(longReach, longReach / it)
    }

    /** Shows the suggested frame in the wide view, and remembers where in the room it is. */
    private fun showScouting(frame: Frame?, picks: List<Frame>, luma: Luma?) {
        val cam = camera ?: return
        if (isDestroyed) return
        // Turning from one landscape side to the other does not recreate the activity.
        display?.rotation?.let { photo.targetRotation = it; analysis.targetRotation = it }
        if (!scouting) return
        // CameraX resets zoom to 1x whenever the app leaves the screen.
        if (cam.cameraInfo.zoomState.value!!.zoomRatio > wideRatio * 1.01f) return showZoom(0f)
        if (luma == null) return

        guide.sceneAspect = luma.w.toFloat() / luma.h
        guide.suggestion = frame
        guide.invalidate()
        val now = rotation
        val before = lastRotation
        lastRotation = now
        if (frame == null) {
            picked = emptyList()
            targets = emptyList()
        } else if (now != null) {
            // The image is older than the sensor reading, so while the phone moves they disagree.
            val still = before != null && now.indices.all { abs(now[it] - before[it]) < 0.003f } // about 0.2 degrees
            if (still || picks !== picked) {
                picked = picks
                val dx = frame.cx - picks[0].cx
                val dy = frame.cy - picks[0].cy
                targets = picks.map { toRoom(it.cx + dx, it.cy + dy, reach().at(widest), now, turns()) }
            }
        }
        if (SystemClock.elapsedRealtime() < messageUntil) return
        if (frame == null) say(getString(R.string.looking))
        else say(getString(R.string.found, closer.joinToString(" / ") { "${it.toInt()}×" }))
    }

    /** Guides the closer view towards the frame, with every movement of the phone. */
    private fun showAim() {
        val now = rotation
        val target = targets.getOrNull(closer.indexOf(zoom))
        if (!aiming || now == null || target == null) return
        val (cx, cy) = toPicture(target, reach().at(zoom), now, turns())
        val frame = Frame(cx, cy, 1f)
        val limit = slack(guide.ready)
        val x = cx - 0.5f
        val y = cy - 0.5f
        val ready = abs(x) <= limit && abs(y) <= limit && abs(guide.roll) <= if (guide.ready) 3 else 2
        if (ready && !guide.ready) guide.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        guide.suggestion = frame
        guide.ready = ready
        guide.invalidate()

        if (SystemClock.elapsedRealtime() < messageUntil) return
        val turn = if (abs(x) <= limit) null else getString(if (x > 0) R.string.turn_right else R.string.turn_left)
        val tilt = if (abs(y) <= limit) null else getString(if (y > 0) R.string.tilt_down else R.string.tilt_up)
        say(
            when {
                turn != null && tilt != null -> getString(R.string.both_moves, turn, tilt)
                turn != null || tilt != null -> turn ?: tilt!!
                !ready -> getString(if (guide.roll > 0) R.string.rotate_clockwise else R.string.rotate_counterclockwise)
                else -> getString(R.string.ready)
            }
        )
    }

    private fun takePhoto() {
        pause()
        taking = true
        setButtons(false)
        say(R.string.saving)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED // a rotation now would discard the photo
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

    private fun finishPhoto(message: Int) {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        taking = false
        setButtons(true)
        if (startOverLater) startOver() else resume()
        startOverLater = false
        say(message, holdMs = 2000)
        hint.postDelayed(::explain, 2000)
    }

    /** Switches to a closer view, or to the wide one for 0. */
    private fun showZoom(wanted: Float) {
        zoom = wanted
        val request = ++zoomRequests
        pause()
        try {
            use(if (wanted == 0f) wideLens else CameraSelector.DEFAULT_BACK_CAMERA)
        } catch (e: Exception) {
            Log.e(TAG, "Switching camera failed", e)
            return say(R.string.camera_failed)
        }
        zoomTo(if (wanted == 0f) wideRatio else wanted, request, tries = 30)
    }

    private fun zoomTo(ratio: Float, request: Int, tries: Int) {
        val future = camera!!.cameraControl.setZoomRatio(ratio)
        future.addListener({
            val failure = runCatching { future.get() }.exceptionOrNull()
            when {
                request != zoomRequests || isDestroyed -> {} // a newer request took over
                failure == null -> resume()
                // A camera that was just opened refuses to zoom until it is running.
                tries > 0 -> hint.postDelayed({ if (request == zoomRequests && !isDestroyed) zoomTo(ratio, request, tries - 1) }, 100)
                else -> {
                    Log.w(TAG, "Zoom to $ratio failed", failure)
                    // If going wide failed, showScouting tries again on the next image.
                    if (zoom == 0f) resume() else zooms.check(R.id.wide)
                }
            }
        }, mainExecutor)
    }

    private fun pause() {
        scouting = false
        aiming = false
        shutter.isEnabled = false
        guide.suggestion = null
        guide.aiming = false
        guide.ready = false
        guide.invalidate()
    }

    private fun resume() {
        shutter.isEnabled = true
        scouting = zoom == 0f
        aiming = zoom != 0f
        guide.aiming = aiming
        explain()
    }

    /** Says why there is no guidance in a closer view, if there is none. */
    private fun explain() {
        if (!aiming) return
        if (rotation == null) say(R.string.no_motion_sensor) else if (targets.isEmpty()) say(R.string.no_frame)
    }

    private fun setButtons(enabled: Boolean) {
        for (id in listOf(R.id.subject, R.id.landscape, R.id.wide, R.id.one, R.id.two))
            findViewById<RadioButton>(id).isEnabled = enabled
    }

    private fun say(message: Int, holdMs: Long = 0) {
        messageUntil = SystemClock.elapsedRealtime() + holdMs
        say(getString(message))
    }

    private fun say(text: String) {
        if (hint.text.toString() != text) hint.text = text // setting it again would repeat it in screen readers
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_GRAVITY) {
            rotation = FloatArray(9).also { SensorManager.getRotationMatrixFromVector(it, event.values) }
            return showAim()
        }
        val (gx, gy, gz) = event.values
        // Pointing nearly straight up or down, "level" has no meaning.
        guide.roll = if (abs(gz) > 8) 0f else {
            val degrees = Math.toDegrees(atan2(gx, gy).toDouble()).toFloat() - 90 * turns()
            Math.IEEEremainder(degrees.toDouble(), 360.0).toFloat()
        }
        guide.invalidate()
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}

    private companion object {
        const val TAG = "FrameScout"
    }
}
