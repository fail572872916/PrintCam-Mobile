package com.codex.printcam

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import android.view.Surface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.net.HttpURLConnection
import java.net.URL

class H264Player {
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var codec: MediaCodec? = null

    suspend fun run(url: String, surface: Surface, onFrame: suspend () -> Unit,
                    onStats: suspend (LiveStreamStats) -> Unit) =
        withContext(Dispatchers.IO) {
            val currentConnection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 15_000
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("Connection", "close")
            }
            connection = currentConnection
            var currentCodec: MediaCodec? = null
            try {
                if (currentConnection.responseCode !in 200..299) {
                    throw IllegalStateException("H.264视频流连接失败 (${currentConnection.responseCode})")
                }
                DataInputStream(BufferedInputStream(currentConnection.inputStream, 128 * 1024)).use { input ->
                    if (input.readInt() != MAGIC) throw IllegalStateException("H.264视频流格式错误")
                    val version = input.readInt()
                    if (version !in 1..2) throw IllegalStateException("不支持的视频流版本：$version")
                    val width = input.readInt()
                    val height = input.readInt()
                    currentCodec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also {
                        codec = it
                        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
                        it.configure(format, surface, null, 0)
                        it.start()
                    }
                    val info = MediaCodec.BufferInfo()
                    var windowStartedAt = SystemClock.elapsedRealtime()
                    var windowBytes = 0L
                    var windowFrames = 0
                    var droppedFrames = 0L
                    var latestLatencyMs = 0
                    while (kotlin.coroutines.coroutineContext.isActive) {
                        val length = input.readInt()
                        val flags = input.readInt()
                        val presentationTimeUs = input.readLong()
                        val createdAtMs = if (version >= 2) input.readLong() else 0L
                        if (length <= 0 || length > MAX_PACKET_SIZE) {
                            throw IllegalStateException("H.264数据包异常：$length")
                        }
                        val bytes = ByteArray(length)
                        input.readFully(bytes)
                        windowBytes += length
                        if (createdAtMs > 0) {
                            latestLatencyMs = (System.currentTimeMillis() - createdAtMs)
                                .coerceIn(0L, 60_000L).toInt()
                        }
                        val inputIndex = currentCodec!!.dequeueInputBuffer(10_000)
                        if (inputIndex < 0) {
                            droppedFrames++
                        } else {
                            currentCodec!!.getInputBuffer(inputIndex)?.apply {
                                clear()
                                put(bytes)
                            }
                            currentCodec!!.queueInputBuffer(inputIndex, 0, bytes.size,
                                presentationTimeUs.coerceAtLeast(0L), flags)
                        }
                        while (true) {
                            val outputIndex = currentCodec!!.dequeueOutputBuffer(info, 0)
                            if (outputIndex < 0) break
                            currentCodec!!.releaseOutputBuffer(outputIndex, true)
                            windowFrames++
                            onFrame()
                        }
                        val now = SystemClock.elapsedRealtime()
                        val elapsed = now - windowStartedAt
                        if (elapsed >= 1_000) {
                            onStats(LiveStreamStats(
                                latencyMs = latestLatencyMs,
                                bitrateKbps = (windowBytes * 8 / elapsed).toInt(),
                                renderFps = (windowFrames * 1_000L / elapsed).toInt(),
                                droppedFrames = droppedFrames,
                                width = width,
                                height = height
                            ))
                            windowStartedAt = now
                            windowBytes = 0
                            windowFrames = 0
                        }
                    }
                }
            } finally {
                codec = null
                try { currentCodec?.stop() } catch (_: Exception) {}
                try { currentCodec?.release() } catch (_: Exception) {}
                connection = null
                currentConnection.disconnect()
            }
        }

    fun stop() {
        try { connection?.disconnect() } catch (_: Exception) {}
        try { codec?.flush() } catch (_: Exception) {}
        connection = null
    }

    private companion object {
        const val MAGIC = 0x50433236
        const val MAX_PACKET_SIZE = 4 * 1024 * 1024
    }
}
