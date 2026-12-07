package com.codex.printcam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

class PrintCamApi(private val endpoint: CameraEndpoint) {
    suspend fun json(path: String, parameters: Map<String, String> = emptyMap()): JSONObject =
        withContext(Dispatchers.IO) {
            val connection = open(endpoint.url(path, parameters))
            connection.requestMethod = "POST"
            connection.doInput = true
            try {
                val code = connection.responseCode
                val input = if (code in 200..299) connection.inputStream else connection.errorStream
                val text = input?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                val json = JSONObject(if (text.isBlank()) "{}" else text)
                if (code !in 200..299 || !json.optBoolean("ok", false)) {
                    throw IllegalStateException(json.optString("error", "请求失败 ($code)"))
                }
                json
            } finally {
                connection.disconnect()
            }
        }

    suspend fun image(path: String): Bitmap? = withContext(Dispatchers.IO) {
        val connection = open(endpoint.url(path, mapOf("_" to System.currentTimeMillis().toString())))
        try {
            if (connection.responseCode !in 200..299) return@withContext null
            connection.inputStream.use(BitmapFactory::decodeStream)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun imageOrError(path: String): Bitmap = withContext(Dispatchers.IO) {
        val connection = open(endpoint.url(path, mapOf("_" to System.currentTimeMillis().toString())))
        try {
            val code = connection.responseCode
            val input = if (code in 200..299) connection.inputStream else connection.errorStream
            val bytes = input?.readBytes() ?: ByteArray(0)
            if (code !in 200..299) {
                val message = JSONObject(String(bytes, Charsets.UTF_8)).optString("error", "请求失败 ($code)")
                throw IllegalStateException(message)
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalStateException("图像解码失败")
        } finally {
            connection.disconnect()
        }
    }

    fun mediaUrl(path: String): String = endpoint.url(path)

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 15_000
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
        }
}

class MjpegClient {
    @Volatile private var connection: HttpURLConnection? = null

    suspend fun run(url: String, onFrame: suspend (Bitmap) -> Unit) = withContext(Dispatchers.IO) {
        val current = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 20_000
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("Connection", "close")
        }
        connection = current
        try {
            if (current.responseCode !in 200..299) {
                throw IllegalStateException("视频流连接失败 (${current.responseCode})")
            }
            coroutineScope {
                val latestFrames = Channel<ByteArray>(Channel.CONFLATED)
                val decoder = launch(Dispatchers.Default) {
                    for (bytes in latestFrames) {
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { onFrame(it) }
                    }
                }
                try {
                    BufferedInputStream(current.inputStream, 128 * 1024).use { input ->
                        var previous = -1
                        var collecting = false
                        var frame = ByteArrayOutputStream(256 * 1024)
                        while (kotlin.coroutines.coroutineContext.isActive) {
                            val value = input.read()
                            if (value < 0) break
                            if (!collecting && previous == 0xFF && value == 0xD8) {
                                collecting = true
                                frame.reset()
                                frame.write(0xFF)
                                frame.write(0xD8)
                            } else if (collecting) {
                                frame.write(value)
                                if (previous == 0xFF && value == 0xD9) {
                                    latestFrames.trySend(frame.toByteArray())
                                    collecting = false
                                    frame = ByteArrayOutputStream(256 * 1024)
                                } else if (frame.size() > 6 * 1024 * 1024) {
                                    collecting = false
                                    frame.reset()
                                }
                            }
                            previous = value
                        }
                    }
                } finally {
                    latestFrames.close()
                    decoder.join()
                }
            }
        } finally {
            connection = null
            current.disconnect()
        }
    }

    fun stop() {
        connection?.disconnect()
        connection = null
    }
}


