package pl.sinusoide.sinuschat.util

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.PointF
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.FaceDetector
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import kotlin.math.abs

class PeekShot(val bitmap: Bitmap, val suspects: List<FaceBox>)

@Suppress("DEPRECATION")
class PeekWatch(context: Context, hurry: Boolean, private val displayDegrees: () -> Int, private val listener: Listener) {

    interface Listener {
        fun onFaces(count: Int): Boolean
        fun onShot(taken: PeekShot)
        fun onBlocked()
    }

    private val app = context.applicationContext
    private val manager = app.getSystemService(CameraManager::class.java)
    private val settleMs = if (hurry) HURRY_MS else SETTLE_MS
    private val busy = HashSet<String>()
    private var stopped = false
    private var opening = false
    private var device: CameraDevice? = null
    private var reader: ImageReader? = null
    private var cameraId: String? = null
    private var sensorDegrees = 0
    private var areaWidth = 0f
    private var areaHeight = 0f
    private var shotWanted = false
    private var seen: List<FaceBox> = emptyList()
    private var hardwareMode = CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
    private var fallback = PeekFallback(false)
    private var blockedTimes = 0
    private var detector: FaceDetector? = null
    private var detectorSize = 0L
    private var bitmap: Bitmap? = null
    private val open = Runnable { openNow() }

    private val availability = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(id: String) {
            busy -= id
            if (device == null && !opening) schedule(settleMs)
        }
        override fun onCameraUnavailable(id: String) {
            busy += id
        }
    }

    fun start() {
        handler.post {
            if (stopped) return@post
            try {
                manager.registerAvailabilityCallback(availability, handler)
            } catch (e: Exception) {
                Log.w(TAG, "start: ${e.message}")
            }
        }
    }

    fun stop() {
        handler.post {
            stopped = true
            handler.removeCallbacks(open)
            try { manager.unregisterAvailabilityCallback(availability) } catch (_: Exception) {}
            close()
        }
    }

    private fun schedule(delay: Long) {
        handler.removeCallbacks(open)
        if (!stopped) handler.postDelayed(open, delay)
    }

    private fun close() {
        try { device?.close() } catch (_: Exception) {}
        device = null
        opening = false
        try { reader?.close() } catch (_: Exception) {}
        reader = null
    }

    private fun drop(why: String) {
        Log.d(TAG, why)
        close()
        if (stopped) return
        schedule(RETRY_MS)
    }

    private fun allowed(): Boolean = try {
        val ops = app.getSystemService(AppOpsManager::class.java)
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_CAMERA, Process.myUid(), app.packageName)
        mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_FOREGROUND
    } catch (_: Exception) { true }

    @SuppressLint("MissingPermission")
    private fun openNow() {
        if (stopped || opening || device != null) return
        if (busy.isNotEmpty()) return
        if (!PeekGuard.hasPermission(app)) return
        if (!allowed()) {
            if (++blockedTimes == 2) listener.onBlocked()
            schedule(if (blockedTimes == 1) SETTLE_MS * 2 else RETRY_MS)
            return
        }
        blockedTimes = 0
        try {
            val id = cameraId ?: pick() ?: return
            opening = true
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    opening = false
                    if (stopped) { camera.close(); return }
                    device = camera
                    begin(camera)
                }
                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (device == null || device === camera) drop("kamera zajęta")
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (device == null || device === camera) drop("błąd kamery $error")
                }
            }, handler)
        } catch (e: Exception) {
            drop("otwieranie: ${e.message}")
        }
    }

    private fun pick(): String? {
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        } ?: return null
        val info = manager.getCameraCharacteristics(id)
        sensorDegrees = info.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270
        info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let {
            areaWidth = it.width().toFloat()
            areaHeight = it.height().toFloat()
        }
        val modes = info.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES) ?: intArrayOf()
        val most = info.get(CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT) ?: 0
        hardwareMode = when {
            most < 2 || areaWidth <= 0f -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE in modes -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL in modes -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL
            else -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
        }
        cameraId = id
        return id
    }

    private fun begin(camera: CameraDevice) {
        try {
            val info = manager.getCameraCharacteristics(camera.id)
            val sizes = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            val size = frameSize(sizes) ?: return drop("brak rozmiaru")
            fallback = PeekFallback(hardwareMode != CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF, hardwareProven)
            fallback.begin(SystemClock.elapsedRealtime())
            val images = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
            reader = images
            images.setOnImageAvailableListener({ onImage(it) }, handler)
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(images.surface)
                set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, hardwareMode)
                info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.let { slowest(it) }?.let {
                    set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
                }
            }.build()
            camera.createCaptureSession(listOf(images.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (stopped || device !== camera) return
                    try {
                        session.setRepeatingRequest(request, results, handler)
                    } catch (e: Exception) {
                        drop("podgląd: ${e.message}")
                    }
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (device === camera) drop("sesja odrzucona")
                }
            }, handler)
        } catch (e: Exception) {
            drop("sesja: ${e.message}")
        }
    }

    private fun slowest(ranges: Array<out Range<Int>>): Range<Int>? =
        ranges.filter { it.upper >= 7 }.minWithOrNull(compareBy({ it.upper }, { it.lower }))

    private fun frameSize(sizes: Array<out Size>): Size? {
        val fit = sizes.filter { maxOf(it.width, it.height) in 480..1280 }
        return fit.minWithOrNull(compareBy(
            { if (abs(it.width.toFloat() / it.height - 4f / 3f) < 0.05f) 0 else 1 },
            { abs(maxOf(it.width, it.height) - FRAME_LONG) }))
            ?: sizes.minByOrNull { abs(maxOf(it.width, it.height) - FRAME_LONG) }
    }

    private val results = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (stopped || hardwareMode == CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF) return
            val faces = result.get(CaptureResult.STATISTICS_FACES) ?: return
            val boxes = faces.filter { it.score >= MIN_SCORE }.map {
                FaceBox(it.bounds.left.toFloat(), it.bounds.top.toFloat(), it.bounds.right.toFloat(), it.bounds.bottom.toFloat())
            }
            if (boxes.isNotEmpty()) {
                hardwareProven = true
                fallback.hardwareSawFace()
            }
            if (!fallback.usesHardware) return
            seen = PeekFaces.distinct(boxes, maxOf(areaWidth, areaHeight))
            shotWanted = listener.onFaces(seen.size) || shotWanted && seen.size >= 2
        }
    }

    private fun onImage(source: ImageReader) {
        val image = try { source.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            if (stopped) return
            if (shotWanted && fallback.usesHardware) {
                shotWanted = false
                val turn = PeekFaces.rotation(sensorDegrees, displayDegrees())
                shoot(image, turn, seen.drop(1).map { PeekFaces.place(it, areaWidth, areaHeight, image.width, image.height, turn, true) })
            }
            if (!fallback.due(now)) return
            val found = inFrame(image)
            if (fallback.software(found.size, SystemClock.elapsedRealtime()) && listener.onFaces(found.size))
                shoot(image, PeekFaces.rotation(sensorDegrees, displayDegrees()), found.drop(1))
        } catch (e: Exception) {
            Log.w(TAG, "klatka: ${e.message}")
        } finally {
            image.close()
        }
    }

    private fun shoot(image: Image, turn: Int, suspects: List<FaceBox>) {
        val planes = image.planes.map { PeekFaces.Plane(it.buffer, it.rowStride, it.pixelStride) }
        val step = maxOf(1, (maxOf(image.width, image.height) + FRAME_LONG - 1) / FRAME_LONG)
        val picture = PeekFaces.color(planes[0], planes[1], planes[2], image.width, image.height, turn, true, step)
        listener.onShot(PeekShot(Bitmap.createBitmap(picture.pixels, picture.width, picture.height, Bitmap.Config.ARGB_8888), suspects))
    }

    private fun inFrame(image: Image): List<FaceBox> {
        val plane = image.planes[0]
        val step = maxOf(1, maxOf(image.width, image.height) / 640)
        val gray = PeekFaces.upright(plane.buffer, plane.rowStride, plane.pixelStride, image.width, image.height,
            PeekFaces.rotation(sensorDegrees, displayDegrees()), step)
        val key = gray.width.toLong() shl 32 or gray.height.toLong()
        if (detector == null || detectorSize != key) {
            detector = FaceDetector(gray.width, gray.height, MAX_FACES)
            bitmap = Bitmap.createBitmap(gray.width, gray.height, Bitmap.Config.RGB_565)
            detectorSize = key
        }
        val frame = bitmap ?: return emptyList()
        frame.setPixels(gray.pixels, 0, gray.width, 0, 0, gray.width, gray.height)
        val found = arrayOfNulls<FaceDetector.Face>(MAX_FACES)
        val n = detector?.findFaces(frame, found) ?: 0
        val middle = PointF()
        val boxes = found.take(n).filterNotNull().map {
            it.getMidPoint(middle)
            val half = it.eyesDistance() * 1.25f
            FaceBox(middle.x - half, middle.y - half, middle.x + half, middle.y + half)
        }
        val wide = gray.width.toFloat()
        val high = gray.height.toFloat()
        return PeekFaces.distinct(boxes, maxOf(wide, high)).map { PeekFaces.place(it, wide, high, gray.width, gray.height, 0, true) }
    }

    companion object {
        private const val TAG = "PeekWatch"
        private const val SETTLE_MS = 600L
        private const val HURRY_MS = 80L
        private const val RETRY_MS = 5_000L
        private const val MIN_SCORE = 40
        private const val MAX_FACES = 4
        private const val FRAME_LONG = 1280
        @Volatile private var hardwareProven = false
        private val handler by lazy { Handler(HandlerThread("peek-guard").apply { start() }.looper) }
    }
}
