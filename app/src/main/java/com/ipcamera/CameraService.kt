package com.ipcamera

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.util.Size
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.ipcamera.security.CertManager
import com.ipcamera.security.CredentialStore
import com.ipcamera.server.CameraServer
import com.ipcamera.server.FrameHub
import java.util.concurrent.Executors

/** Foreground service: runs the camera + HTTPS server so streaming survives the screen turning off. */
class CameraService : LifecycleService() {

    private var server: CameraServer? = null
    private var provider: ProcessCameraProvider? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private var lastEncode = 0L
    private val encoder = JpegEncoder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY

        startAsForeground()
        val creds = CredentialStore(this)
        if (!creds.hasCredentials()) { // never serve without a password
            Log.e(TAG, "No credentials configured; refusing to start")
            stopSelf(); return START_NOT_STICKY
        }
        try {
            val ssl = CertManager(filesDir, creds).sslFactory()
            server = CameraServer(PORT, this, creds, ssl).also { it.start(5000, false) }
        } catch (e: Exception) {
            Log.e(TAG, "Server failed to start", e); stopSelf(); return START_NOT_STICKY
        }
        FrameHub.reset(); FrameHub.running = true
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ipcamera:stream").apply { acquire() }
        startCamera(creds.getBoolean(PREF_FRONT, false))
        running = true
        return START_NOT_STICKY
    }

    private fun startCamera(front: Boolean) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val p = future.get().also { provider = it }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy(AspectRatio.RATIO_16_9, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                        .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build()
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .setOutputImageRotationEnabled(true) // CameraX rotates; no per-frame Bitmap rotation
                .build()
            analysis.setAnalyzer(analysisExecutor) { image ->
                try {
                    val now = System.currentTimeMillis()
                    if (FrameHub.wanted() && now - lastEncode >= FRAME_INTERVAL_MS) {
                        lastEncode = now
                        FrameHub.publish(encoder.encode(image, JPEG_QUALITY))
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Frame encode failed", e)
                } finally {
                    image.close()
                }
            }
            val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            try {
                p.unbindAll()
                p.bindToLifecycle(this, selector, analysis)
            } catch (e: Exception) {
                Log.e(TAG, "Camera bind failed", e); stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Camera streaming", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CameraService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("IP Camera is streaming")
            .setContentText("Camera is active and reachable on your local network")
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    override fun onDestroy() {
        running = false
        FrameHub.running = false; FrameHub.reset()
        runCatching { provider?.unbindAll() }
        // Closing TLS sockets does network I/O, which Android forbids on the main thread.
        server?.let { s -> Thread({ runCatching { s.stop() } }, "server-stop").start() }
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        const val PORT = 8443
        const val PREF_FRONT = "use_front_camera"
        const val ACTION_STOP = "com.ipcamera.STOP"
        private const val TAG = "CameraService"
        private const val CHANNEL = "stream"
        private const val FRAME_INTERVAL_MS = 40L // ~25 fps cap; camera rate is usually the real limit
        private const val JPEG_QUALITY = 70
        @Volatile var running = false
    }
}
