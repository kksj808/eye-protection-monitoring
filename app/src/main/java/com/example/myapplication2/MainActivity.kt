@file:OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
package com.example.myapplication2

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.CompoundButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.google.common.util.concurrent.ListenableFuture
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import kotlin.math.hypot

class MainActivity : AppCompatActivity() {

    private val requestPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ -> }

    private var singleProviderFuture: ListenableFuture<ProcessCameraProvider>? = null
    private var singleLandmarker: FaceLandmarker? = null
    private var singleBoundCamera: androidx.camera.core.Camera? = null
    private var isMeasuring = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // 顶栏标题
        supportActionBar?.apply {
            setDisplayShowTitleEnabled(true)
            title = "护眼监控"
        }

        val switch = findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.switch_monitor)
        val desc = findViewById<TextView>(R.id.desc)
        val btnMeasure = findViewById<Button>(R.id.btn_measure_once)
        val intervalLabel = findViewById<TextView>(R.id.interval_label)
        val seek = findViewById<SeekBar>(R.id.seek_interval)
        val distanceLabel = findViewById<TextView>(R.id.distance_label)
        val distanceSeek = findViewById<SeekBar>(R.id.seek_distance)

        // 初始化进度（单位：秒）
        val sp = getSharedPreferences(PrefsKeys.PREFS_NAME, MODE_PRIVATE)
        val initMs = sp.getLong(PrefsKeys.ALERT_INTERVAL_MS, 30_000L)
        val initSec = (initMs / 1000).toInt().coerceIn(5, 120)
        seek.progress = initSec
        intervalLabel.text = "提醒间隔：${initSec} 秒"

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                // 四舍五入到5的倍数
                var sec = ((progress + 2) / 5) * 5
                if (sec < 5) sec = 5
                if (sec > 120) sec = 120
                if (sec != progress) seek.progress = sec
                intervalLabel.text = "提醒间隔：${sec} 秒"
                sp.edit().putLong(PrefsKeys.ALERT_INTERVAL_MS, sec * 1000L).apply()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 距离阈值（厘米）初始化与监听（30-200，步进5）
        val initCm = sp.getInt(PrefsKeys.DISTANCE_THRESHOLD_CM, 100)
        val initCmClamped = initCm.coerceIn(30, 200)
        distanceSeek.progress = initCmClamped
        distanceLabel.text = "提醒距离：${initCmClamped} cm"

        distanceSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                var cm = ((progress + 2) / 5) * 5
                if (cm < 30) cm = 30
                if (cm > 200) cm = 200
                if (cm != progress) distanceSeek.progress = cm
                distanceLabel.text = "提醒距离：${cm} cm"
                sp.edit().putInt(PrefsKeys.DISTANCE_THRESHOLD_CM, cm).apply()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        switch.setOnCheckedChangeListener { _: CompoundButton, isChecked: Boolean ->
            if (isChecked) {
                if (ensurePermissions()) {
                    if (ensureOverlayPermission()) {
                        startMonitorService()
                    } else {
                        switch.isChecked = false
                    }
                } else {
                    requestNeededPermissions()
                    switch.isChecked = false
                }
            } else {
                stopMonitorService()
                AlertOverlay.dismiss()
            }
        }

        btnMeasure.setOnClickListener {
            if (!ensurePermissions()) {
                requestNeededPermissions(); return@setOnClickListener
            }
            if (!isMeasuring) runSingleMeasurement(desc)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!AlertOverlay.canDrawOverlays(this)) {
            ensureOverlayPermission()
        }
    }

    private fun ensurePermissions(): Boolean {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        return perms.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissionsLauncher.launch(perms.toTypedArray())
    }

    private fun ensureOverlayPermission(): Boolean {
        if (AlertOverlay.canDrawOverlays(this)) return true
        AlertDialog.Builder(this)
            .setTitle("需要悬浮窗权限")
            .setMessage("用于在其它应用上方显示护眼提醒，请在系统设置中开启。")
            .setNegativeButton("稍后", null)
            .setPositiveButton("去开启") { _, _ ->
                val uri = Uri.parse("package:$packageName")
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
            }
            .show()
        return false
    }

    private fun startMonitorService() {
        val intent = Intent(this, DistanceMonitorService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopMonitorService() {
        val intent = Intent(this, DistanceMonitorService::class.java)
        stopService(intent)
    }

    private fun runSingleMeasurement(descView: TextView) {
        isMeasuring = true
        singleLandmarker = FaceLandmarker.createFromFile(this, "model/face_landmarker.task")
        singleProviderFuture = ProcessCameraProvider.getInstance(this)
        singleProviderFuture?.addListener({
            val provider = singleProviderFuture?.get() ?: return@addListener
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            analysis.setAnalyzer(ContextCompat.getMainExecutor(this)) { imageProxy ->
                try {
                    val distance = analyzeOnce(provider, imageProxy)
                    if (distance != null) {
                        val text = "当前估算距离：${String.format("%.0f", distance * 100)} cm"
                        descView.text = text
                        if (distance < 0.5) showAlert("检测到距离小于50厘米")
                        cleanupSingle()
                    }
                } finally {
                    imageProxy.close()
                }
            }

            val selector = androidx.camera.core.CameraSelector.DEFAULT_FRONT_CAMERA
            provider.unbindAll()
            singleBoundCamera = provider.bindToLifecycle(this, selector, analysis)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeOnce(provider: ProcessCameraProvider, imageProxy: ImageProxy): Double? {
        val landmarker = singleLandmarker ?: return null
        val bitmap = imageProxy.toBitmap() ?: return null
        val mpImage: MPImage = BitmapImageBuilder(bitmap).build()
        val result = landmarker.detect(mpImage)
        val faces = result.faceLandmarks()
        if (faces.isNullOrEmpty()) return null

        val landmarks = faces[0]
        if (landmarks.size <= 263) return null
        val p1 = landmarks[33]
        val p2 = landmarks[263]
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val x1 = p1.x() * w
        val y1 = p1.y() * h
        val x2 = p2.x() * w
        val y2 = p2.y() * h
        val eyePixelWidth = hypot(x2 - x1, y2 - y1)

        val camInfo = singleBoundCamera?.cameraInfo ?: return null
        val c2 = Camera2CameraInfo.from(camInfo)
        val focalMm = c2.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val sensorSize = c2.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val pixelArraySize = c2.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val imageWidthPx = pixelArraySize?.width ?: bitmap.width

        val realEyeWidthMm = 63.0
        val pixelSizeMm = sensorSize.width.toDouble() / imageWidthPx.toDouble()
        val objectOnSensorMm = eyePixelWidth.toDouble() * pixelSizeMm
        val distanceMm = (realEyeWidthMm * focalMm.toDouble()) / objectOnSensorMm
        return distanceMm / 1000.0
    }

    private fun cleanupSingle() {
        try { singleProviderFuture?.get()?.unbindAll() } catch (_: Throwable) {}
        try { singleLandmarker?.close() } catch (_: Throwable) {}
        singleBoundCamera = null
        isMeasuring = false
    }

    private fun showAlert(msg: String) {
        AlertDialog.Builder(this)
            .setTitle("护眼提醒")
            .setMessage(msg)
            .setPositiveButton("知道了", null)
            .show()
    }
}

private fun ImageProxy.toBitmap(): Bitmap? {
    return when (format) { ImageFormat.YUV_420_888 -> yuv420ToBitmap(); else -> null }
}

private fun ImageProxy.yuv420ToBitmap(): Bitmap? {
    val yPlane = planes[0]; val uPlane = planes[1]; val vPlane = planes[2]
    val yBuffer = yPlane.buffer; val uBuffer = uPlane.buffer; val vBuffer = vPlane.buffer
    val ySize = yBuffer.remaining(); val uSize = uBuffer.remaining(); val vSize = vBuffer.remaining()
    val nv21 = ByteArray(ySize + uSize + vSize)
    yBuffer.get(nv21, 0, ySize)
    val uBytes = ByteArray(uSize); uBuffer.get(uBytes)
    val vBytes = ByteArray(vSize); vBuffer.get(vBytes)
    var pos = ySize; var i = 0
    while (i < vSize && i < uSize) { nv21[pos++] = vBytes[i]; nv21[pos++] = uBytes[i]; i++ }
    val yuvImage = android.graphics.YuvImage(nv21, ImageFormat.NV21, width, height, null)
    val out = java.io.ByteArrayOutputStream()
    yuvImage.compressToJpeg(android.graphics.Rect(0, 0, width, height), 80, out)
    val bytes = out.toByteArray()
    return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}
