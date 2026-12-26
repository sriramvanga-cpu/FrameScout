package com.framescout

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
import android.view.ViewGroup
import android.widget.Button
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
import java.text.DecimalFormat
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
    private lateinit var numbers: List<Button> // on the corner of each frame, to choose it

    private val analysisThread = Executors.newSingleThreadExecutor()
    private val eyes by lazy { Eyes(assets) { runOnUiThread { say(R.string.models_failed, holdMs = 5000) } } } // only for [analysisThread]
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

    /** The usual zooms of the closer buttons this phone can offer. A chosen frame changes the nearest one to what fits it. */
    private var closer = emptyList<Float>()
    private var button = -1 // which of [closer] is on; -1 is the wide view
    private var zoom = 0f // of the closer view
    private var zoomRequests = 0
    private var longReach = 0.7f // half the longer side of the 1x view, one metre away
    @Volatile private var scout = Scout(Mode.SUBJECT, emptyList())

    /** True while the wide view is on screen, and not while zooming or taking a photo. */
    @Volatile private var scouting = false
    private var aiming = false // the same for a closer view

    private var taking = false
    private var startOverLater = false // switching cameras now would lose the photo being taken

    @Volatile private var rotation: FloatArray? = null
    private var lastRotation: FloatArray? = null // at the previous image
    private var picked = emptyList<Pick>()
    private var chosen = -1 // which of [picked]
    private var targets = emptyList<List<FloatArray>>() // room directions of what each of [closer] goes to, for each of [picked]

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
        guide.onChoose = ::choose
        numbers = GuideView.COLOURS.mapIndexed { i, colour ->
            Button(this).apply {
                text = "${i + 1}"
                textSize = 20f
                setTextColor(Color.BLACK)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colour) }
                stateListAnimator = null // its shadow lifts the button above the hint and the switches
                visibility = View.GONE
                setOnClickListener { choose(i) }
                val side = (48 * resources.displayMetrics.density).toInt()
                // Behind the hint and the switches, so those always stay in reach.
                (guide.parent as ViewGroup).run { addView(this@apply, indexOfChild(this@MainActivity.hint), FrameLayout.LayoutParams(side, side)) }
            }
        }
        modes.setOnCheckedChangeListener { _, _ -> startOver() }
        zooms.setOnCheckedChangeListener { _, id ->
            showZoom(closer.indexOf(if (id == R.id.one) 1f else if (id == R.id.two) 2f else 0f))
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
        analysisThread.execute { eyes.close() }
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
        chosen = -1
        targets = emptyList()
        if (camera == null) return
        if (button < 0) showZoom(-1) else tapWide()
    }

    /** Not zooms.check(), which also reports the old button and so would switch cameras on the way. */
    private fun tapWide() {
        findViewById<RadioButton>(R.id.wide).isChecked = true
    }

    private fun analyse(image: ImageProxy) {
        val facing = rotation // now, because the models take longer than the phone holds still
        val current = scout
        var luma: Luma? = null
        var lookedAt = 0L
        val frames = image.use {
            if (!scouting) return@use emptyList()
            val shot = it.planes[0].run { toLuma(buffer, it.width, it.height, rowStride, pixelStride) }
            luma = shot
            current.next(shot) {
                // The old frames belong to another scene, and choosing new ones takes a while.
                runOnUiThread { if (current === scout) showScouting(emptyList(), emptyList(), shot, facing, R.string.choosing) }
                eyes.look(it).also { lookedAt = SystemClock.elapsedRealtime() }
            }
        }
        if (lookedAt > 0) Log.i(TAG, "Choosing frames ${SystemClock.elapsedRealtime() - lookedAt} ms")
        val picks = current.picked
        runOnUiThread { if (current === scout) showScouting(frames, picks, luma, facing) }
    }

    private fun turns() = display?.rotation ?: 0

    private fun reach() = guide.sceneAspect.let {
        if (it < 1) Reach(longReach * it, longReach) else Reach(longReach, longReach / it)
    }

    /** Shows the suggested frames in the wide view, and remembers where in the room they are. */
    private fun showScouting(frames: List<Frame>, picks: List<Pick>, luma: Luma?, now: FloatArray?, noneYet: Int = R.string.looking) {
        val cam = camera ?: return
        if (isDestroyed) return
        // Turning from one landscape side to the other does not recreate the activity.
        display?.rotation?.let { photo.targetRotation = it; analysis.targetRotation = it }
        if (!scouting) return
        // CameraX resets zoom to 1x whenever the app leaves the screen.
        if (cam.cameraInfo.zoomState.value!!.zoomRatio > wideRatio * 1.01f) return showZoom(-1)
        if (luma == null) return

        guide.sceneAspect = luma.w.toFloat() / luma.h
        guide.frames = frames
        if (frames.isEmpty() || picks !== picked) {
            picked = picks
            chosen = if (frames.size == 1) 0 else -1
            targets = emptyList()
        }
        showChoice()
        val before = lastRotation
        lastRotation = now
        if (frames.isNotEmpty() && now != null) {
            // The image is older than the sensor reading, so while the phone moves they disagree.
            val still = before != null && now.indices.all { abs(now[it] - before[it]) < 0.003f } // about 0.2 degrees
            if (still || targets.isEmpty()) {
                val dx = frames[0].cx - picks[0].frame.cx
                val dy = frames[0].cy - picks[0].frame.cy
                val wide = reach().at(widest)
                targets = picks.map { pick ->
                    pick.closer.map { toRoom(middle(it.cx + dx, it.size, wide.x), middle(it.cy + dy, it.size, wide.y), wide, now, turns()) }
                }
            }
        }
        if (SystemClock.elapsedRealtime() < messageUntil) return
        say(
            when {
                frames.isEmpty() -> getString(noneYet)
                chosen < 0 -> getString(R.string.found_several, frames.size)
                else -> {
                    val fits = zoomName(widest / picks[chosen].frame.size)
                    if (frames.size == 1) getString(R.string.found, fits) else getString(R.string.chosen, chosen + 1, fits)
                }
            }
        )
    }

    private fun choose(number: Int) {
        if (number !in picked.indices) return // the frames changed between the touch and this call
        chosen = number
        showChoice()
    }

    private fun zoomName(zoom: Float) = getString(R.string.zoom, DecimalFormat("0.#").format(zoom))

    /** What a closer button zooms to: what its frame needs, or its usual zoom when no frame is chosen. */
    private fun zoomOf(button: Int) = picked.getOrNull(chosen)?.let { widest / it.closer[button].size } ?: closer[button]

    /** Marks the chosen frame and names its zooms, and puts a number on each frame when there are several. */
    private fun showChoice() {
        guide.chosen = chosen
        guide.invalidate()
        for ((i, usual) in closer.withIndex())
            findViewById<RadioButton>(if (usual == 1f) R.id.one else R.id.two).text = zoomName(zoomOf(i))
        for ((i, number) in numbers.withIndex()) {
            val frame = guide.frames.getOrNull(i).takeIf { !aiming && guide.frames.size > 1 }
            number.visibility = if (frame == null) View.GONE else View.VISIBLE
            if (frame == null) continue
            val corner = guide.rect(frame)
            val side = number.layoutParams.height
            number.translationX = corner.left
            number.translationY = corner.bottom - side // sideways, the hint covers the top
            // A small frame can share its corner with a large one.
            for (other in numbers.take(i)) if (abs(number.translationX - other.translationX) < side && abs(number.translationY - other.translationY) < side)
                number.translationX = other.translationX + side
            number.isSelected = i == chosen
            number.contentDescription = getString(R.string.frame_number, i + 1, guide.frames.size)
        }
    }

    /** Guides the closer view towards the frame, with every movement of the phone. */
    private fun showAim() {
        val now = rotation
        val target = targets.getOrNull(chosen)?.getOrNull(button)
        if (!aiming || now == null || target == null) return
        val (cx, cy) = toPicture(target, reach().at(zoom), now, turns())
        val frame = Frame(cx, cy, 1f)
        val limit = slack(guide.ready, widest / zoom)
        val x = cx - 0.5f
        val y = cy - 0.5f
        val ready = abs(x) <= limit && abs(y) <= limit && abs(guide.roll) <= if (guide.ready) 3 else 2
        if (ready && !guide.ready) guide.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        guide.frames = listOf(frame)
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

    /** Switches to the closer view of a button, or to the wide one for -1. */
    private fun showZoom(wanted: Int) {
        button = wanted
        if (wanted >= 0) {
            if (chosen < 0) chosen = guide.frames.nearest(0.5f, 0.5f) // zoomed in without choosing
            zoom = zoomOf(wanted)
        }
        val onWideLens = wanted < 0 || zoom < 0.99f
        val request = ++zoomRequests
        pause()
        try {
            // A frame wider than 1x only fits in the wide view, so that camera zooms in instead.
            use(if (onWideLens) wideLens else CameraSelector.DEFAULT_BACK_CAMERA)
        } catch (e: Exception) {
            Log.e(TAG, "Switching camera failed", e)
            return say(R.string.camera_failed)
        }
        zoomTo(if (wanted < 0) wideRatio else if (onWideLens) wideRatio * zoom / widest else zoom, request, tries = 30)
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
                    if (button < 0) resume() else tapWide()
                }
            }
        }, mainExecutor)
    }

    private fun pause() {
        scouting = false
        aiming = false
        shutter.isEnabled = false
        guide.frames = emptyList()
        guide.aiming = false
        guide.ready = false
        showChoice()
    }

    private fun resume() {
        shutter.isEnabled = true
        scouting = button < 0
        aiming = button >= 0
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
