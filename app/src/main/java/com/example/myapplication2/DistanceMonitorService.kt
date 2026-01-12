@file:OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
package com.example.myapplication2

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.os.Build
import android.os.IBinder
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.google.common.util.concurrent.ListenableFuture
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.nio.ByteBuffer
import kotlin.math.hypot

class DistanceMonitorService : LifecycleService() {

    private var cameraProviderFuture: ListenableFuture<ProcessCameraProvider>? = null
    private var faceLandmarker: FaceLandmarker? = null
    private var boundCamera: androidx.camera.core.Camera? = null
    private var lastAlertTime = 0L

    override fun onCreate() {
        super.onCreate()
        setupNotification()
        initFaceLandmarker()
        startCameraAnalysis()
    }

    override fun onDestroy() {
        try {
            cameraProviderFuture?.get()?.unbindAll()
        } catch (_: Throwable) {}
        try {
            faceLandmarker?.close()
        } catch (_: Throwable) {}
        AlertOverlay.dismiss()
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        // We don't provide binding
        return super.onBind(intent)
    }

    private fun setupNotification() {
        val channelId = "eye_protect_service"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "护眼监控", NotificationManager.IMPORTANCE_MIN)
            nm.createNotificationChannel(channel)
        }
        val notif = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("护眼监控运行中")
            .setContentText("正在监测与屏幕的视距")
            .setOngoing(true)
            .build()
        startForeground(1001, notif)
    }

    private fun initFaceLandmarker() {
        // 使用默认配置从资产文件创建
        faceLandmarker = FaceLandmarker.createFromFile(this, "model/face_landmarker.task")
    }

    private fun startCameraAnalysis() {
        cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture?.addListener({
            val cameraProvider = cameraProviderFuture?.get() ?: return@addListener
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            analysis.setAnalyzer(ContextCompat.getMainExecutor(this)) { imageProxy ->
                try {
                    analyzeFrame(cameraProvider, imageProxy)
                } finally {
                    imageProxy.close()
                }
            }

            val cameraSelector = androidx.camera.core.CameraSelector.DEFAULT_FRONT_CAMERA
            cameraProvider.unbindAll()
            boundCamera = cameraProvider.bindToLifecycle(this, cameraSelector, analysis)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeFrame(provider: ProcessCameraProvider, imageProxy: ImageProxy) {
        val faceResult = faceLandmarker ?: return

        val bitmap = imageProxy.toBitmap() ?: return
        val mpImage: MPImage = BitmapImageBuilder(bitmap).build()
        val result = faceResult.detect(mpImage)
        val faces = result?.faceLandmarks()
        if (faces.isNullOrEmpty()) return

        val landmarks = faces[0]
        // 使用MediaPipe FaceMesh的近似索引：33(右眼外侧) 与 263(左眼外侧)
        if (landmarks.size <= 263) return
        val p1 = landmarks[33]
        val p2 = landmarks[263]
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val x1 = p1.x() * w
        val y1 = p1.y() * h
        val x2 = p2.x() * w
        val y2 = p2.y() * h
        val eyePixelWidth = hypot(x2 - x1, y2 - y1)

        // 获取相机参数以估算距离
        val camInfo = boundCamera?.cameraInfo ?: return
        val camera2Info = Camera2CameraInfo.from(camInfo)
        val characteristics = camera2Info.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        val focalMm = characteristics?.firstOrNull() ?: return
        val sensorSize = camera2Info.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val sensorWidthMm = sensorSize?.width ?: return
        val pixelArraySize = camera2Info.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val imageWidthPx = pixelArraySize?.width ?: bitmap.width

        // 以人眼瞳距平均值约63mm估算
        val realEyeWidthMm = 63.0
        val pixelSizeMm = sensorWidthMm.toDouble() / imageWidthPx.toDouble()
        val objectOnSensorMm = eyePixelWidth.toDouble() * pixelSizeMm
        val distanceMm = (realEyeWidthMm * focalMm.toDouble()) / objectOnSensorMm
        val distanceMeters = distanceMm / 1000.0
        val threshold = getThresholdMeters()

        if (distanceMeters < threshold) {
            val now = System.currentTimeMillis()
            val interval = getAlertIntervalMs()
            if (now - lastAlertTime >= interval) {
                lastAlertTime = now
                vibrateOnce(300)
                // 优先使用系统悬浮窗；权限不足时回退为全屏通知
                val shown = AlertOverlay.tryShow(this, distanceMeters, threshold)
                if (!shown) {
                    triggerAlert()
                }
            }
        } else {
            AlertOverlay.dismiss()
        }
    }

    private fun triggerAlert() {
        val channelId = "eye_protect_alert"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "护眼提醒", NotificationManager.IMPORTANCE_HIGH)
            nm.createNotificationChannel(channel)
        }
        val fullScreenIntent = Intent(this, AlertActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        )
        val notif = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("请远离屏幕")
            .setContentText("检测到视距过近")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(pendingIntent, true)
            .build()
        nm.notify(2002, notif)
    }

    private fun getAlertIntervalMs(): Long {
        return try {
            val sp = getSharedPreferences(PrefsKeys.PREFS_NAME, Context.MODE_PRIVATE)
            sp.getLong(PrefsKeys.ALERT_INTERVAL_MS, 30_000L)
        } catch (_: Throwable) { 30_000L }
    }

    private fun getThresholdMeters(): Double {
        return try {
            val sp = getSharedPreferences(PrefsKeys.PREFS_NAME, Context.MODE_PRIVATE)
            val cm = sp.getInt(PrefsKeys.DISTANCE_THRESHOLD_CM, 100)
            cm / 100.0
        } catch (_: Throwable) { 1.0 }
    }

    private fun vibrateOnce(durationMs: Long) {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager
                val v = vm.defaultVibrator
                if (Build.VERSION.SDK_INT >= 26) {
                    v.vibrate(android.os.VibrationEffect.createOneShot(durationMs, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION") v.vibrate(durationMs)
                }
            } else {
                val v = getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
                if (Build.VERSION.SDK_INT >= 26) {
                    v.vibrate(android.os.VibrationEffect.createOneShot(durationMs, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION") v.vibrate(durationMs)
                }
            }
        } catch (_: Throwable) { }
    }
}

private fun ImageProxy.toBitmap(): Bitmap? {
    return when (format) {
        ImageFormat.YUV_420_888 -> yuv420ToBitmap()
        else -> null
    }
}

private fun ImageProxy.yuv420ToBitmap(): Bitmap? {
    val yPlane = planes[0]
    val uPlane = planes[1]
    val vPlane = planes[2]
    val yBuffer = yPlane.buffer
    val uBuffer = uPlane.buffer
    val vBuffer = vPlane.buffer
    val ySize = yBuffer.remaining()
    val uSize = uBuffer.remaining()
    val vSize = vBuffer.remaining()
    val nv21 = ByteArray(ySize + uSize + vSize)
    yBuffer.get(nv21, 0, ySize)
    // VU order
    val uBytes = ByteArray(uSize); uBuffer.get(uBytes)
    val vBytes = ByteArray(vSize); vBuffer.get(vBytes)
    var pos = ySize
    var i = 0
    while (i < vSize && i < uSize) {
        nv21[pos++] = vBytes[i]
        nv21[pos++] = uBytes[i]
        i++
    }
    val yuvImage = android.graphics.YuvImage(nv21, ImageFormat.NV21, width, height, null)
    val out = java.io.ByteArrayOutputStream()
    yuvImage.compressToJpeg(android.graphics.Rect(0, 0, width, height), 80, out)
    val imageBytes = out.toByteArray()
    return android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
}

