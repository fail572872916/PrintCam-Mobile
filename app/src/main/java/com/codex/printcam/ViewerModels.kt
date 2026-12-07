package com.codex.printcam

import android.net.Uri

data class CameraEndpoint(val name: String, val connectionUrl: String) {
    private val source: Uri = Uri.parse(connectionUrl)
    val host: String get() = source.host.orEmpty()

    fun url(path: String, parameters: Map<String, String> = emptyMap()): String {
        val builder = Uri.Builder()
            .scheme(source.scheme ?: "http")
            .encodedAuthority(source.encodedAuthority)
            .encodedPath(if (path.startsWith('/')) path else "/$path")
        source.getQueryParameter("token")?.let { builder.appendQueryParameter("token", it) }
        parameters.forEach { (key, value) -> builder.appendQueryParameter(key, value) }
        return builder.build().toString()
    }

    fun isValid(): Boolean = (source.scheme == "http" || source.scheme == "https")
        && !source.host.isNullOrBlank()
}

data class CameraStatus(
    val fps: Int = 10,
    val quality: Int = 72,
    val timelapse: Int = 0,
    val torch: Boolean = false,
    val recording: Boolean = false,
    val recordingAvailable: Boolean = false,
    val ecoMode: Boolean = false,
    val cameraEnabled: Boolean = true,
    val cameraControlAvailable: Boolean = false,
    val autoLight: Boolean = true,
    val ecoCaptureInProgress: Boolean = false,
    val h264Available: Boolean = false,
    val videoWidth: Int = 1280,
    val videoHeight: Int = 720,
    val videoFps: Int = 15,
    val videoBitrateKbps: Int = 1600,
    val publicLowDataMode: Boolean = false,
    val h264Viewers: Int = 0,
    val h264DroppedPackets: Long = 0,
    val batteryPercent: Int? = null,
    val batteryTemperatureC: Double? = null,
    val batteryCharging: Boolean? = null,
    val batteryFull: Boolean? = null,
    val lastError: String = ""
)

data class LiveStreamStats(
    val latencyMs: Int = 0,
    val bitrateKbps: Int = 0,
    val renderFps: Int = 0,
    val droppedFrames: Long = 0,
    val width: Int = 0,
    val height: Int = 0
)

data class MediaItem(
    val name: String,
    val time: String,
    val bytes: Long,
    val url: String
)
