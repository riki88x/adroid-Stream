package com.astream.app.stream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import android.view.SurfaceView
import androidx.core.app.NotificationCompat
import com.astream.app.R
import com.astream.app.ui.MainActivity
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.input.sources.audio.InternalAudioSource
import com.pedro.encoder.input.sources.audio.MixAudioSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.sources.video.NoVideoSource
import com.pedro.encoder.input.sources.video.ScreenSource
import com.pedro.encoder.input.video.CameraHelper
import com.pedro.library.generic.GenericStream

class StreamService : Service(), ConnectChecker {
    inner class LocalBinder : Binder() {
        fun service(): StreamService = this@StreamService
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var listener: ((String) -> Unit)? = null

    private lateinit var stream: GenericStream
    private var mediaProjection: MediaProjection? = null
    private var prepared = false
    private var streaming = false
    private var foreground = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
        stream = GenericStream(applicationContext, this, NoVideoSource(), SilentAudioSource()).apply {
            getGlInterface().setForceRender(true, 30)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopStreaming()
            stopSelf()
            return START_NOT_STICKY
        }

        val request = intent?.let(::requestFrom) 
        if (request == null) {
            // Un reinicio sin datos no puede promover el servicio a mediaProjection.
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val projectionData = projectionDataFrom(intent)
        val error = startStreaming(request, resultCode, projectionData)
        if (error != null) {
            stopStreaming()
            publish(error)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    fun setListener(listener: ((String) -> Unit)?) {
        this.listener = listener
    }

    fun isStreaming(): Boolean = streaming

    fun startStreaming(
        request: StreamRequest,
        resultCode: Int,
        projectionData: Intent?,
    ): String? {
        val projectionGranted = resultCode != 0 && projectionData != null
        if (request.needsProjection() && !projectionGranted) {
            return getString(R.string.error_projection)
        }

        // Android 14+: el tipo mediaProjection solo es legal después del consentimiento.
        val started = startInForeground(
            includeCamera = request.needsCamera(),
            includeMic = request.needsMicrophone(),
            includeProjection = request.needsProjection() && projectionGranted,
        )
        if (!started) return getString(R.string.error_projection)

        if (request.needsProjection()) {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection?.stop()
            mediaProjection = try {
                manager.getMediaProjection(resultCode, projectionData!!)
            } catch (error: SecurityException) {
                return error.message ?: getString(R.string.error_projection)
            }
            if (mediaProjection == null) return getString(R.string.error_projection)
        }

        return try {
            if (!prepared) {
                val landscape = resources.displayMetrics.widthPixels >= resources.displayMetrics.heightPixels
                val rotation = if (landscape) 0 else 90
                val videoOk = stream.prepareVideo(1280, 720, 2_500_000, fps = 30, rotation = rotation)
                val audioOk = stream.prepareAudio(
                    sampleRate = 44_100,
                    isStereo = true,
                    bitrate = 128_000,
                    echoCanceler = request.audioMode == AudioMode.MEDIA_AND_MIC,
                    noiseSuppressor = request.audioMode == AudioMode.MEDIA_AND_MIC,
                )
                if (!videoOk || !audioOk) return getString(R.string.error_prepare)
                prepared = true
            }

            applyVideoSource(request)
            applyAudioSource(request)
            stream.startStream(request.publishUrl())
            streaming = true
            publish(getString(R.string.status_connecting))

            if (request.videoMode == VideoMode.SCREEN && request.previewMode != PreviewMode.OFF) {
                CameraPreviewService.start(this, request.previewMode == PreviewMode.FRONT)
            }
            null
        } catch (error: Exception) {
            stopStreaming()
            error.message ?: getString(R.string.error_prepare)
        }
    }

    fun startCameraPreview(surfaceView: SurfaceView) {
        if (!stream.isOnPreview) {
            stream.startPreview(surfaceView, autoHandle = true)
        }
    }

    fun stopCameraPreview() {
        if (::stream.isInitialized && stream.isOnPreview) stream.stopPreview(true)
    }

    fun stopStreaming() {
        CameraPreviewService.stop(this)
        stopCameraPreview()
        if (::stream.isInitialized && stream.isStreaming) stream.stopStream()
        streaming = false
        mediaProjection?.stop()
        mediaProjection = null
        publish(getString(R.string.status_stopped))
        if (foreground) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
        }
    }

    private fun applyVideoSource(request: StreamRequest) {
        when (request.videoMode) {
            VideoMode.SCREEN -> {
                val projection = mediaProjection ?: throw IllegalStateException(getString(R.string.error_projection))
                stream.changeVideoSource(ScreenSource(applicationContext, projection))
            }
            VideoMode.CAMERA_FRONT, VideoMode.CAMERA_BACK -> {
                val camera = Camera2Source(applicationContext)
                val wantFront = request.videoMode == VideoMode.CAMERA_FRONT
                val isFront = camera.getCameraFacing() == CameraHelper.Facing.FRONT
                if (wantFront != isFront) camera.switchCamera()
                stream.changeVideoSource(camera)
            }
        }
        val rotation = currentRotation()
        stream.getGlInterface().setCameraOrientation(rotation)
    }

    private fun applyAudioSource(request: StreamRequest) {
        val source: AudioSource = when (request.audioMode) {
            AudioMode.MUTED -> SilentAudioSource()
            AudioMode.MEDIA -> {
                val projection = mediaProjection ?: throw IllegalStateException(getString(R.string.error_projection))
                InternalAudioSource(projection)
            }
            AudioMode.MEDIA_AND_MIC -> {
                val projection = mediaProjection ?: throw IllegalStateException(getString(R.string.error_projection))
                MixAudioSource(projection).also { it.microphoneVolume = 2f }
            }
        }
        stream.changeAudioSource(source)
    }

    private fun currentRotation(): Int {
        val display = (getSystemService(DISPLAY_SERVICE) as DisplayManager).getDisplay(android.view.Display.DEFAULT_DISPLAY)
        return when (display?.rotation) {
            Surface.ROTATION_90 -> 270
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 90
            else -> 0
        }
    }

    private fun startInForeground(
        includeCamera: Boolean,
        includeMic: Boolean,
        includeProjection: Boolean,
    ): Boolean {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var type = 0
            if (includeProjection) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (includeCamera) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (includeMic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (type == 0) return false
            return try {
                startForeground(NOTIFY_ID, notification, type)
                foreground = true
                true
            } catch (_: SecurityException) {
                false
            }
        }
        startForeground(NOTIFY_ID, notification)
        foreground = true
        return true
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, StreamService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_stream)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, getString(R.string.notification_stop), stop)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private fun publish(message: String) {
        mainHandler.post { listener?.invoke(message) }
    }

    override fun onDestroy() {
        stopStreaming()
        if (::stream.isInitialized) stream.release()
        super.onDestroy()
    }

    override fun onConnectionStarted(url: String) {
        publish(getString(R.string.status_connecting))
    }

    override fun onConnectionSuccess() {
        publish(getString(R.string.status_live))
    }

    override fun onNewBitrate(bitrate: Long) = Unit

    override fun onConnectionFailed(reason: String) {
        publish(getString(R.string.status_error, reason))
        streaming = false
    }

    override fun onDisconnect() {
        publish(getString(R.string.status_stopped))
        streaming = false
    }

    override fun onAuthError() {
        publish(getString(R.string.status_error, "autenticación"))
    }

    override fun onAuthSuccess() = Unit

    companion object {
        const val ACTION_STOP = "com.astream.app.STOP"
        private const val ACTION_START = "com.astream.app.START"
        private const val CHANNEL_ID = "astream_stream"
        private const val NOTIFY_ID = 41
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_PROJECTION = "projection"
        private const val EXTRA_URL = "url"
        private const val EXTRA_KEY = "key"
        private const val EXTRA_DESTINATION = "destination"
        private const val EXTRA_AUDIO = "audio"
        private const val EXTRA_VIDEO = "video"
        private const val EXTRA_PREVIEW = "preview"

        fun start(context: Context, request: StreamRequest, resultCode: Int, projectionData: Intent?) {
            val intent = Intent(context, StreamService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION, projectionData)
                putExtra(EXTRA_URL, request.ingestUrl)
                putExtra(EXTRA_KEY, request.streamKey)
                putExtra(EXTRA_DESTINATION, request.destination.name)
                putExtra(EXTRA_AUDIO, request.audioMode.name)
                putExtra(EXTRA_VIDEO, request.videoMode.name)
                putExtra(EXTRA_PREVIEW, request.previewMode.name)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, StreamService::class.java))
        }

        private fun requestFrom(intent: Intent): StreamRequest? {
            if (intent.action != ACTION_START) return null
            val destination = intent.getStringExtra(EXTRA_DESTINATION) ?: return null
            val audio = intent.getStringExtra(EXTRA_AUDIO) ?: return null
            val video = intent.getStringExtra(EXTRA_VIDEO) ?: return null
            val preview = intent.getStringExtra(EXTRA_PREVIEW) ?: return null
            return StreamRequest(
                destination = Destination.valueOf(destination),
                ingestUrl = intent.getStringExtra(EXTRA_URL).orEmpty(),
                streamKey = intent.getStringExtra(EXTRA_KEY).orEmpty(),
                audioMode = AudioMode.valueOf(audio),
                videoMode = VideoMode.valueOf(video),
                previewMode = PreviewMode.valueOf(preview),
            )
        }

        private fun projectionDataFrom(intent: Intent): Intent? {
            return if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(EXTRA_PROJECTION, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_PROJECTION)
            }
        }
    }
}
