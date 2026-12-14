package hu.gerysdetailgarage.detailcam

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lastAdjust = 0L
    private val exec = Executors.newSingleThreadExecutor()

    private val askCamera =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startCamera() else status.text = "A kamera engedélye nélkül nem működik."
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        preview = findViewById(R.id.preview)
        status = findViewById(R.id.status)
        findViewById<View>(R.id.shutter).setOnClickListener { takePhoto() }
        preview.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_UP) {
                val p = preview.meteringPointFactory.createPoint(e.x, e.y)
                camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(p).build())
                v.performClick()
            }
            true
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) startCamera() else askCamera.launch(Manifest.permission.CAMERA)
    }

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()

            val prev = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }

            val capBuilder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setJpegQuality(100)
                .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            Camera2Interop.Extender(capBuilder)
                .setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
                .setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)
            val cap = capBuilder.build()

            val ana = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build().also { it.setAnalyzer(exec, ::analyze) }

            provider.unbindAll()
            camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, prev, cap, ana)
            imageCapture = cap
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(img: ImageProxy) {
        try {
            val plane = img.planes[0]
            val buf = plane.buffer
            val rs = plane.rowStride
            var sum = 0L; var n = 0; var hi = 0
            var y = 0
            while (y < img.height) {
                var x = 0
                while (x < img.width) {
                    val v = buf.get(y * rs + x).toInt() and 0xFF
                    sum += v; n++
                    if (v >= 250) hi++
                    x += 6
                }
                y += 6
            }
            if (n > 0) adjust((sum / n).toInt(), hi * 100f / n)
        } finally {
            img.close()
        }
    }

    private fun adjust(mean: Int, clip: Float) {
        val cam = camera ?: return
        val st = cam.cameraInfo.exposureState
        if (!st.isExposureCompensationSupported) return
        val now = SystemClock.uptimeMillis()
        if (now - lastAdjust < 700) return
        lastAdjust = now

        val cur = st.exposureCompensationIndex
        val r = st.exposureCompensationRange
        val want = when {
            clip > 1.5f -> cur - 1
            mean < 95 && clip < 0.5f -> cur + 1
            mean > 150 -> cur - 1
            else -> cur
        }.coerceIn(r.lower, r.upper)
        if (want != cur) cam.cameraControl.setExposureCompensationIndex(want)

        val ev = want * st.exposureCompensationStep.toFloat()
        val note = when {
            clip > 3f && want <= r.lower -> "Tükröződés! Lépj oldalra."
            clip > 1.5f -> "Tükröződés csökkentése…"
            else -> "Kiegyensúlyozva"
        }
        runOnUiThread { status.text = String.format(Locale.US, "%s  ·  EV %+.1f", note, ev) }
    }

    private fun takePhoto() {
        val cap = imageCapture ?: return
        val name = "DetailCam_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DetailCam")
        }
        val opts = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv
        ).build()
        cap.takePicture(opts, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(o: ImageCapture.OutputFileResults) {
                    Toast.makeText(this@MainActivity, "Mentve: Képek/DetailCam", Toast.LENGTH_SHORT).show()
                }
                override fun onError(e: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "Mentési hiba: " + e.message, Toast.LENGTH_LONG).show()
                }
            })
    }
}
