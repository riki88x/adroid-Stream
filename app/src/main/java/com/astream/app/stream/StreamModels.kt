package com.astream.app.stream

enum class Destination {
    TWITCH,
    YOUTUBE,
    X,
    CUSTOM,
    PC,
}

enum class AudioMode {
    MEDIA,
    MEDIA_AND_MIC,
    MUTED,
}

enum class VideoMode {
    SCREEN,
    CAMERA_FRONT,
    CAMERA_BACK,
}

enum class PreviewMode {
    OFF,
    FRONT,
    BACK,
}

data class StreamRequest(
    val destination: Destination,
    val ingestUrl: String,
    val streamKey: String,
    val audioMode: AudioMode,
    val videoMode: VideoMode,
    val previewMode: PreviewMode,
) {
    fun publishUrl(): String = StreamUrls.join(ingestUrl, streamKey)

    fun needsProjection(): Boolean {
        return videoMode == VideoMode.SCREEN || audioMode != AudioMode.MUTED
    }

    fun needsMicrophone(): Boolean = audioMode == AudioMode.MEDIA_AND_MIC

    fun needsCamera(): Boolean {
        return videoMode != VideoMode.SCREEN || previewMode != PreviewMode.OFF
    }
}

object StreamUrls {
    const val TWITCH = "rtmp://ingest.global-contribute.live-video.net/app"
    const val YOUTUBE = "rtmp://a.rtmp.youtube.com/live2"

    fun defaultUrl(destination: Destination): String = when (destination) {
        Destination.TWITCH -> TWITCH
        Destination.YOUTUBE -> YOUTUBE
        Destination.X -> ""
        Destination.CUSTOM -> ""
        Destination.PC -> "rtmp://192.168.1.10:1935/live"
    }

    fun join(base: String, key: String): String {
        val cleanBase = base.trim().trimEnd('/')
        val cleanKey = key.trim().trim('/')
        if (cleanKey.isEmpty()) return cleanBase
        if (cleanBase.endsWith("/$cleanKey")) return cleanBase
        return "$cleanBase/$cleanKey"
    }

    fun isRtmp(url: String): Boolean {
        val value = url.trim().lowercase()
        return value.startsWith("rtmp://") || value.startsWith("rtmps://")
    }
}
