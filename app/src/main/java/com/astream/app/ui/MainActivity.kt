package com.astream.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.astream.app.R
import com.astream.app.databinding.ActivityMainBinding
import com.astream.app.stream.AudioMode
import com.astream.app.stream.Destination
import com.astream.app.stream.PreviewMode
import com.astream.app.stream.StreamRequest
import com.astream.app.stream.StreamService
import com.astream.app.stream.StreamUrls
import com.astream.app.stream.VideoMode

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var streamService: StreamService? = null
    private var bound = false
    private var pendingRequest: StreamRequest? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        if (granted.values.all { it }) {
            continueAfterPermissions()
        } else {
            setStatus(getString(R.string.error_permissions), error = true)
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val request = pendingRequest
        if (request == null || result.resultCode != RESULT_OK || result.data == null) {
            setStatus(getString(R.string.error_projection), error = true)
            return@registerForActivityResult
        }
        beginStream(request, result.resultCode, result.data)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = (binder as StreamService.LocalBinder).service()
            streamService = service
            bound = true
            service.setListener { message ->
                val live = message == getString(R.string.status_live)
                setStatus(message, error = message.startsWith("Error"))
                binding.startStopButton.text = getString(
                    if (service.isStreaming() || live) R.string.btn_stop else R.string.btn_start,
                )
            }
            if (service.isStreaming()) {
                binding.startStopButton.text = getString(R.string.btn_stop)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bound = false
            streamService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.destinationGroup.setOnCheckedChangeListener { _, _ -> applyDestination() }
        binding.videoGroup.setOnCheckedChangeListener { _, _ -> updateCameraSurface() }
        applyDestination()
        updateCameraSurface()

        binding.overlayPermissionButton.setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName"),
                ),
            )
        }
        binding.copyScrcpyButton.setOnClickListener {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("scrcpy", getString(R.string.scrcpy_commands)))
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        }
        binding.startStopButton.setOnClickListener {
            if (streamService?.isStreaming() == true) stopStream() else requestStart()
        }
    }

    override fun onStart() {
        super.onStart()
        bindService(Intent(this, StreamService::class.java), connection, BIND_AUTO_CREATE)
    }

    override fun onStop() {
        if (bound) {
            streamService?.setListener(null)
            unbindService(connection)
            bound = false
        }
        super.onStop()
    }

    private fun applyDestination() {
        val destination = selectedDestination()
        val url = StreamUrls.defaultUrl(destination)
        if (url.isNotEmpty() || destination == Destination.X || destination == Destination.CUSTOM) {
            if (binding.urlInput.text.isNullOrBlank() || destinationChanged(destination)) {
                binding.urlInput.setText(url)
            }
        }
        binding.destinationHelp.text = getString(
            when (destination) {
                Destination.TWITCH -> R.string.twitch_help
                Destination.YOUTUBE -> R.string.youtube_help
                Destination.X -> R.string.x_help
                Destination.CUSTOM -> R.string.custom_help
                Destination.PC -> R.string.pc_help
            },
        )
        binding.urlLayout.helperText = when (destination) {
            Destination.X -> getString(R.string.hint_x_url)
            Destination.CUSTOM -> getString(R.string.hint_custom_url)
            Destination.PC -> getString(R.string.hint_pc_url)
            else -> null
        }
        binding.keyLayout.helperText = if (destination == Destination.PC) {
            getString(R.string.hint_pc_key)
        } else {
            getString(R.string.hint_stream_key)
        }
        lastDestination = destination
    }

    private var lastDestination: Destination? = null

    private fun destinationChanged(destination: Destination): Boolean {
        return lastDestination != null && lastDestination != destination
    }

    private fun requestStart() {
        val request = readRequest() ?: return
        pendingRequest = request
        val needed = mutableListOf<String>()
        if (request.needsMicrophone() && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (request.needsCamera() && !hasPermission(Manifest.permission.CAMERA)) {
            needed += Manifest.permission.CAMERA
        }
        if (Build.VERSION.SDK_INT >= 33 && !hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            continueAfterPermissions()
        }
    }

    private fun continueAfterPermissions() {
        val request = pendingRequest ?: return
        if (request.previewMode != PreviewMode.OFF &&
            request.videoMode == VideoMode.SCREEN &&
            !Settings.canDrawOverlays(this)
        ) {
            setStatus(getString(R.string.error_overlay), error = true)
            return
        }
        if (request.needsProjection()) {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(manager.createScreenCaptureIntent())
        } else {
            beginStream(request, RESULT_OK, null)
        }
    }

    private fun beginStream(request: StreamRequest, resultCode: Int, data: Intent?) {
        // El servicio tiene que estar en primer plano antes de getMediaProjection (Android 14+).
        StreamService.start(this)
        val service = streamService
        if (service == null) {
            setStatus(getString(R.string.status_connecting), error = false)
            binding.root.postDelayed({ beginStream(request, resultCode, data) }, 250)
            return
        }
        val error = service.startStreaming(request, resultCode, data)
        if (error != null) {
            setStatus(error, error = true)
        } else {
            binding.startStopButton.text = getString(R.string.btn_stop)
            setStatus(getString(R.string.status_connecting), error = false)
            if (request.videoMode != VideoMode.SCREEN) {
                service.startCameraPreview(binding.cameraSurface)
            }
        }
    }

    private fun updateCameraSurface() {
        val cameraSource = selectedVideo() != VideoMode.SCREEN
        binding.cameraSurface.visibility = if (cameraSource) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun stopStream() {
        streamService?.stopStreaming()
        binding.startStopButton.text = getString(R.string.btn_start)
        setStatus(getString(R.string.status_stopped), error = false)
    }

    private fun readRequest(): StreamRequest? {
        val destination = selectedDestination()
        val url = binding.urlInput.text?.toString().orEmpty().trim()
        val key = binding.keyInput.text?.toString().orEmpty().trim()
        if (url.isEmpty()) {
            setStatus(getString(R.string.error_missing_url), error = true)
            return null
        }
        if (!StreamUrls.isRtmp(url)) {
            setStatus(getString(R.string.error_bad_url), error = true)
            return null
        }
        if (key.isEmpty() && destination != Destination.PC) {
            setStatus(getString(R.string.error_missing_key), error = true)
            return null
        }
        return StreamRequest(
            destination = destination,
            ingestUrl = url,
            streamKey = key.ifEmpty { "astream" },
            audioMode = selectedAudio(),
            videoMode = selectedVideo(),
            previewMode = selectedPreview(),
        )
    }

    private fun selectedDestination(): Destination = when (binding.destinationGroup.checkedRadioButtonId) {
        R.id.destYoutube -> Destination.YOUTUBE
        R.id.destX -> Destination.X
        R.id.destCustom -> Destination.CUSTOM
        R.id.destPc -> Destination.PC
        else -> Destination.TWITCH
    }

    private fun selectedAudio(): AudioMode = when (binding.audioGroup.checkedRadioButtonId) {
        R.id.audioMediaMic -> AudioMode.MEDIA_AND_MIC
        R.id.audioMuted -> AudioMode.MUTED
        else -> AudioMode.MEDIA
    }

    private fun selectedVideo(): VideoMode = when (binding.videoGroup.checkedRadioButtonId) {
        R.id.videoCameraFront -> VideoMode.CAMERA_FRONT
        R.id.videoCameraBack -> VideoMode.CAMERA_BACK
        else -> VideoMode.SCREEN
    }

    private fun selectedPreview(): PreviewMode = when (binding.previewGroup.checkedRadioButtonId) {
        R.id.previewFront -> PreviewMode.FRONT
        R.id.previewBack -> PreviewMode.BACK
        else -> PreviewMode.OFF
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun setStatus(message: String, error: Boolean) {
        binding.statusText.text = message
        binding.statusText.setTextColor(
            ContextCompat.getColor(this, if (error) R.color.astream_error else R.color.astream_live),
        )
    }
}
