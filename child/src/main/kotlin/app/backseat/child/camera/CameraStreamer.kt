package app.backseat.child.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Display
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * [CameraFeed] on CameraX image analysis: about 640×480 (the nearest size the camera has), the newest
 * frame only, at most one every [FRAME_INTERVAL_MS], JPEG at the first of [FRAME_QUALITIES] that keeps
 * it within [CAMERA_MAX_FRAME_BYTES] ([fitFrame]), upright for the display rotation when the feed
 * starts ([feedRotation]). The night setting changes only how long the camera exposes ([NightMode]). No preview, no audio, nothing written to
 * disk: each frame is encoded in memory and handed to [frames].
 *
 * [start] and [stop] run on the main thread (the controller's); frames are converted on a thread of
 * their own. The camera is bound to [lifecycleOwner], the service's, so it is released when the service
 * goes even if [stop] was never called. Call [close] when the service is destroyed.
 */
@OptIn(ExperimentalCamera2Interop::class)
class CameraStreamer(private val context: Context, private val lifecycleOwner: LifecycleOwner) : CameraFeed {

    private val _frames = MutableSharedFlow<ByteArray>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val frames: SharedFlow<ByteArray> = _frames.asSharedFlow()

    private val _failures = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val failures: Flow<Unit> = _failures.asSharedFlow()

    /** One thread, so frames never overlap and the encoder's buffers can be reused. */
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "backseat-camera") }
    private val mainExecutor = ContextCompat.getMainExecutor(context)

    // Main thread only.
    private var night = false
    /** What each camera (true: the back one) can do at night, once it could be read. */
    private val nightModes = mutableMapOf<Boolean, NightMode?>()
    /** Bumped by every [start] and [stop]: a provider that arrives for an older session is not used. */
    private var session = 0
    private var bound: Bound? = null
    /** The last landscape rotation the display reported; the fallback while it reads portrait. */
    private var lastLandscape: Int? = null

    private class Bound(
        val provider: ProcessCameraProvider,
        val analysis: ImageAnalysis,
        val encoder: Encoder,
        val camera: Camera,
        val stateObserver: Observer<CameraState>,
        val back: Boolean,
    ) {
        /** The camera has exposure options of ours that must be cleared again. */
        var nightApplied = false
    }

    override fun start(useBackCamera: Boolean, night: Boolean) {
        stop()
        this.night = night
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "camera: no camera permission; the camera stays off")
            throw SecurityException("no camera permission")
        }
        val current = ++session
        val display = displayRotation()
        lastLandscape = rememberLandscape(lastLandscape, display)
        val rotation = feedRotation(display, lastLandscape)
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                if (current != session) return@addListener // stopped, or started again, meanwhile
                try {
                    bind(future.get(), useBackCamera, rotation)
                } catch (e: Exception) {
                    fail("camera: cannot start the ${if (useBackCamera) "back" else "front"} camera", e)
                }
            },
            mainExecutor,
        )
    }

    override fun stop() {
        session++
        val was = bound ?: return
        bound = null
        was.encoder.active = false // a frame being converted right now is not sent
        was.camera.cameraInfo.cameraState.removeObserver(was.stateObserver)
        was.analysis.clearAnalyzer()
        was.provider.unbind(was.analysis)
    }

    override fun setNight(on: Boolean) {
        night = on
        bound?.let(::applyNight) // else [bind] is still to come, and does it
    }

    override fun nightAvailable(useBackCamera: Boolean): Boolean = nightModeOf(useBackCamera) != null

    private fun nightModeOf(back: Boolean): NightMode? {
        if (back in nightModes) return nightModes[back]
        try {
            val manager = context.getSystemService(CameraManager::class.java)
            val facing = if (back) CameraMetadata.LENS_FACING_BACK else CameraMetadata.LENS_FACING_FRONT
            val camera = manager.cameraIdList.map(manager::getCameraCharacteristics)
                .firstOrNull { it[CameraCharacteristics.LENS_FACING] == facing } ?: return null
            val mode = nightMode(
                manualSensor = camera[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]
                    ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true,
                exposureNs = camera[CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE]?.let { it.lower..it.upper },
                iso = camera[CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE]?.let { it.lower..it.upper },
                fps = camera[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty().map { it.lower..it.upper },
            )
            nightModes[back] = mode
            Log.i(TAG, "camera: night on the ${if (back) "back" else "front"} camera: ${mode ?: "none"}")
            return mode
        } catch (e: Exception) {
            Log.w(TAG, "camera: cannot read what the camera can do", e)
            return null
        }
    }

    /** Gives the running camera its night exposure, or its usual one back. */
    private fun applyNight(to: Bound) {
        when (val mode = if (night) nightModeOf(to.back) else null) {
            null -> {
                if (!to.nightApplied) return
                to.nightApplied = false
                to.encoder.meter = null
                Camera2CameraControl.from(to.camera.cameraControl).clearCaptureRequestOptions()
            }
            is NightMode.SlowAuto -> {
                to.nightApplied = true
                val options = CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(mode.fps.first, mode.fps.last))
                    .build()
                Camera2CameraControl.from(to.camera.cameraControl).setCaptureRequestOptions(options)
            }
            is NightMode.Manual -> {
                val meter = NightMeter(mode.limits)
                expose(to, meter.exposure)
                to.encoder.meter = meter
            }
        }
    }

    private fun expose(to: Bound, exposure: NightExposure) {
        to.nightApplied = true
        val options = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure.timeNs)
            .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, exposure.iso)
            .setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(exposure.timeNs, FRAME_INTERVAL_MS * 1_000_000))
            .build()
        Camera2CameraControl.from(to.camera.cameraControl).setCaptureRequestOptions(options)
    }

    /** The [meter] asks for another exposure; called on [worker]. */
    private fun remeter(meter: NightMeter, exposure: NightExposure) = mainExecutor.execute {
        val now = bound ?: return@execute
        if (now.encoder.meter === meter) expose(now, exposure) // else night, or this feed, is over
    }

    /**
     * The display's rotation, reported while the app is in front (main thread). Landscape ones are
     * remembered, so a feed started with the screen off is still upright for the way the phone is mounted.
     */
    fun displayRotationSeen(rotation: Int) {
        lastLandscape = rememberLandscape(lastLandscape, rotation)
    }

    /** Stops the feed and ends the conversion thread. Nothing may be called afterwards. */
    fun close() {
        stop()
        worker.shutdown()
    }

    private fun bind(provider: ProcessCameraProvider, back: Boolean, rotation: Int) {
        val selector = if (back) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    )
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            // CameraX turns the buffer upright for the target rotation, so the encoder never rotates.
            .setOutputImageRotationEnabled(true)
            .setTargetRotation(rotation)
            .build()
        val encoder = Encoder()
        analysis.setAnalyzer(worker, encoder)
        val camera = provider.bindToLifecycle(lifecycleOwner, selector, analysis)
        val observer = Observer<CameraState> { state ->
            val error = state.error ?: return@Observer
            // CameraX retries these by itself; anything else (in use, disabled, fatal) ends the feed.
            if (error.code == CameraState.ERROR_OTHER_RECOVERABLE_ERROR) return@Observer
            fail("camera: stopped, error ${error.code} (${errorName(error.code)})", error.cause)
        }
        val now = Bound(provider, analysis, encoder, camera, observer, back)
        bound = now
        applyNight(now)
        camera.cameraInfo.cameraState.observe(lifecycleOwner, observer)
    }

    /** Logs once, releases the camera and tells the controller. */
    private fun fail(message: String, cause: Throwable?) {
        Log.w(TAG, message, cause)
        stop()
        _failures.tryEmit(Unit)
    }

    /**
     * The display's rotation now. The activity is landscape-only, so it reads portrait only without the
     * activity (a keyguard, the screen just switched off); [feedRotation] then uses the last landscape.
     */
    private fun displayRotation(): Int =
        context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
            ?: Surface.ROTATION_0

    /**
     * Runs on [worker] only, one per camera session. Skips frames inside [FRAME_INTERVAL_MS]; reuses its
     * bitmap and output buffer. Says once per session when frames need a lower quality to fit.
     */
    private inner class Encoder : ImageAnalysis.Analyzer {
        @Volatile var active = true
        /** Set while night is steered by hand. */
        @Volatile var meter: NightMeter? = null
        private var lastAt = 0L
        private var bitmap: Bitmap? = null
        private val out = ByteArrayOutputStream(OUT_BUFFER_BYTES)
        private var loweredLogged = false

        override fun analyze(image: ImageProxy) {
            image.use {
                val now = SystemClock.elapsedRealtime()
                if (!active || now - lastAt < FRAME_INTERVAL_MS) return
                lastAt = now
                meter?.let { meter ->
                    val plane = it.planes[0]
                    meter.onFrame(meanLuma(plane.buffer, it.width, it.height, plane.rowStride))?.let { next -> remeter(meter, next) }
                }
                val picture = toBitmap(it)
                val frame = fitFrame { quality ->
                    out.reset()
                    picture.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    out.toByteArray()
                }
                if (frame.quality != FRAME_QUALITIES.first() && !loweredLogged) {
                    loweredLogged = true
                    Log.i(TAG, "camera: a frame was over $CAMERA_MAX_FRAME_BYTES bytes; quality ${frame.quality} now gives ${frame.bytes.size} bytes")
                }
                if (active) _frames.tryEmit(frame.bytes)
            }
        }

        /** Copies into the same bitmap every time when the rows are packed; otherwise lets CameraX convert. */
        private fun toBitmap(image: ImageProxy): Bitmap {
            val plane = image.planes[0]
            if (plane.pixelStride != 4 || plane.rowStride != image.width * 4) return image.toBitmap()
            val reused = bitmap?.takeIf { it.width == image.width && it.height == image.height }
                ?: createBitmap(image.width, image.height).also { bitmap = it }
            plane.buffer.rewind()
            reused.copyPixelsFromBuffer(plane.buffer)
            return reused
        }
    }

    private companion object {
        const val TAG = "Backseat"
        val SIZE = Size(640, 480)
        const val FRAME_INTERVAL_MS = 100L
        const val OUT_BUFFER_BYTES = CAMERA_MAX_FRAME_BYTES

        fun errorName(code: Int): String = when (code) {
            CameraState.ERROR_CAMERA_IN_USE -> "in use"
            CameraState.ERROR_MAX_CAMERAS_IN_USE -> "too many cameras in use"
            CameraState.ERROR_STREAM_CONFIG -> "stream config"
            CameraState.ERROR_CAMERA_DISABLED -> "disabled"
            CameraState.ERROR_CAMERA_FATAL_ERROR -> "fatal"
            CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> "do not disturb"
            else -> "other"
        }
    }
}
