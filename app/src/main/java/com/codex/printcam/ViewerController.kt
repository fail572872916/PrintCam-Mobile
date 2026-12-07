package com.codex.printcam

import android.content.Context
import android.graphics.Bitmap
import android.view.Surface
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class ViewerController(
    context: Context,
    private val download: (String, String) -> Unit
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preferences = appContext.getSharedPreferences("viewer_bookmarks", Context.MODE_PRIVATE)
    private var streamJob: Job? = null
    private var refreshJob: Job? = null
    private var h264Player: H264Player? = null
    private var snapshotJob: Job? = null
    @Volatile private var lastStreamFrameAt = 0L
    private val videoSurfaces = LinkedHashSet<Surface>()
    private var activeVideoSurface: Surface? = null

    val bookmarks = mutableStateListOf<CameraEndpoint>()
    val timeline = mutableStateListOf<MediaItem>()
    val clips = mutableStateListOf<MediaItem>()
    val recordings = mutableStateListOf<MediaItem>()

    var endpoint by mutableStateOf<CameraEndpoint?>(null)
        private set
    var status by mutableStateOf<CameraStatus?>(null)
        private set
    var frame by mutableStateOf<Bitmap?>(null)
        private set
    var online by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("请选择或扫码连接摄像头")
        private set
    var liveEnabled by mutableStateOf(true)
        private set
    var h264Active by mutableStateOf(false)
        private set
    var liveStats by mutableStateOf(LiveStreamStats())
        private set

    init {
        loadBookmarks()
        liveEnabled = preferences.getBoolean("live_enabled", true)
        val last = preferences.getString("last_connected", null)
        val target = last?.let { url -> bookmarks.firstOrNull { it.connectionUrl == url } }
            ?: bookmarks.firstOrNull()
        target?.let(::connect)
    }

    fun saveAndConnect(name: String, connectionUrl: String) {
        val candidate = CameraEndpoint(name.ifBlank { "打印机摄像头" }, connectionUrl.trim())
        if (!candidate.isValid()) {
            message = "连接链接不完整，请重新扫码"
            return
        }
        val index = bookmarks.indexOfFirst { it.name == candidate.name }
        if (index >= 0) bookmarks[index] = candidate else bookmarks += candidate
        persistBookmarks()
        connect(candidate)
    }

    fun applyLiveEnabled(enabled: Boolean) {
        if (liveEnabled == enabled && (!enabled || streamJob?.isActive == true)) return
        liveEnabled = enabled
        preferences.edit().putBoolean("live_enabled", enabled).apply()
        if (enabled) enableRemoteCameraAndStartStream() else stopStream()
    }

    @Synchronized
    fun attachVideoSurface(surface: Surface) {
        videoSurfaces.remove(surface)
        videoSurfaces.add(surface)
        val previous = activeVideoSurface
        activeVideoSurface = surface
        if (liveEnabled && previous !== surface) startStream()
    }

    @Synchronized
    fun detachVideoSurface(surface: Surface) {
        videoSurfaces.remove(surface)
        if (activeVideoSurface !== surface) return
        activeVideoSurface = videoSurfaces.lastOrNull()
        stopStreamJobs()
        if (liveEnabled && activeVideoSurface != null) startStream()
    }

    private fun enableRemoteCameraAndStartStream() {
        val selected = endpoint ?: run {
            message = "请先连接摄像头，再开启实时视频"
            return
        }
        scope.launch {
            busy = true
            message = "正在唤醒摄像头"
            try {
                if (PrintCamApi(selected).json("/api/status").optBoolean("cameraEnabled", true).not()) {
                    message = "摄像头已关闭，请先打开摄像头开关"
                    refreshStatus(PrintCamApi(selected))
                    return@launch
                }
                val json = PrintCamApi(selected).json("/api/settings",
                    mapOf("eco" to "false"))
                status = parseStatus(json)
                message = "低延迟模式已启用，正在连接实时视频"
                startStream()
            } catch (error: Exception) {
                message = "开启摄像头失败：${error.message}"
            } finally {
                busy = false
            }
        }
    }

    private fun startStream() {
        if (status?.cameraEnabled == false) return
        val selected = endpoint ?: run {
            message = "请先连接摄像头，再开启实时视频"
            return
        }
        val surface = synchronized(this) { activeVideoSurface }
        if (surface == null || !surface.isValid) {
            message = "正在等待监控画面加载"
            return
        }
        stopStreamJobs()
        frame = null
        h264Active = false
        lastStreamFrameAt = 0L
        message = "正在开启H.264实时视频"
        streamJob = scope.launch {
            while (isActive) {
                val player = H264Player()
                h264Player = player
                try {
                    player.run(selected.url("/stream.h264"), surface,
                        onFrame = {
                            lastStreamFrameAt = System.currentTimeMillis()
                            withContext(Dispatchers.Main) {
                                h264Active = true
                                frame = null
                                message = "H.264实时视频已连接"
                            }
                        },
                        onStats = { stats ->
                            withContext(Dispatchers.Main) { liveStats = stats }
                        }
                    )
                    h264Active = false
                    message = "H.264视频流中断，正在重连"
                } catch (_: CancellationException) {
                    return@launch
                } catch (error: Exception) {
                    h264Active = false
                    message = "H.264视频流：${error.message}，正在重连"
                } finally {
                    if (h264Player === player) h264Player = null
                    player.stop()
                }
                delay(3_000)
            }
        }
        snapshotJob = scope.launch {
            delay(3_000)
            while (isActive) {
                val streamStalled = System.currentTimeMillis() - lastStreamFrameAt > 2_500
                if (streamStalled) {
                    try {
                        val bitmap = PrintCamApi(selected).imageOrError("/snapshot.jpg")
                        withContext(Dispatchers.Main) {
                            frame = bitmap
                            if (System.currentTimeMillis() - lastStreamFrameAt > 2_500) {
                                h264Active = false
                                message = "H.264流未出帧，正在使用快照画面（约2帧/秒）"
                            }
                        }
                    } catch (error: Exception) {
                        withContext(Dispatchers.Main) {
                            message = "摄像头在线但未出图：${error.message}（请在摄像头手机上重启服务或检查省电模式）"
                        }
                    }
                }
                delay(500)
            }
        }
    }

    private fun stopStreamJobs() {
        streamJob?.cancel()
        streamJob = null
        snapshotJob?.cancel()
        snapshotJob = null
        h264Player?.stop()
        h264Player = null
        h264Active = false
        liveStats = LiveStreamStats()
        lastStreamFrameAt = 0L
    }

    private fun stopStream() {
        stopStreamJobs()
        frame = null
        h264Active = false
        if (online) message = "实时视频已关闭"
    }

    fun connect(selected: CameraEndpoint) {
        Log.i("PrintCamViewer", "Connecting to camera")
        endpoint = selected
        status = null
        preferences.edit().putString("last_connected", selected.connectionUrl).apply()
        online = false
        message = "正在连接 ${selected.name}"
        stopStream()
        refreshJob?.cancel()

        val api = PrintCamApi(selected)
        refreshJob = scope.launch {
            var refreshCounter = 0
            while (isActive) {
                refreshStatus(api)
                if (++refreshCounter % 8 == 0) refreshMedia()
                delay(4_000)
            }
        }
        refreshMedia()
        if (liveEnabled) enableRemoteCameraAndStartStream()
    }

    fun refreshMedia() {
        val selected = endpoint ?: return
        val api = PrintCamApi(selected)
        scope.launch {
            try {
                val timelineItems = media(api, "/api/timeline", "/media/timelapse/")
                val clipItems = media(api, "/api/clips", "/media/clips/")
                val recordingItems = media(api, "/api/recordings", "/media/recordings/")
                timeline.replaceWith(timelineItems)
                clips.replaceWith(clipItems)
                recordings.replaceWith(recordingItems)
            } catch (error: Exception) {
                message = error.message ?: "刷新媒体失败"
            }
        }
    }

    fun setCameraEnabled(enabled: Boolean) {
        Log.i("PrintCamViewer", "Requesting remote camera setting; enabled=$enabled")
        command("/api/settings", mapOf("cameraEnabled" to enabled.toString())) { json ->
            status = parseStatus(json)
            if (enabled) {
                message = "摄像头正在开启"
                if (liveEnabled) scope.launch { delay(1_200); startStream() }
            } else {
                stopStream()
                message = "摄像头已关闭，服务保持在线"
            }
        }
    }

    fun applySettings(fps: Int, quality: Int, timelapse: Int,
                      torch: Boolean, ecoMode: Boolean,
                      autoLight: Boolean = status?.autoLight ?: true) {
        command("/api/settings", mapOf(
            "fps" to fps.toString(),
            "quality" to quality.toString(),
            "timelapse" to timelapse.toString(),
            "torch" to torch.toString(),
            "eco" to ecoMode.toString(),
            "autoLight" to autoLight.toString()
        )) { json -> status = parseStatus(json); message = "设置已应用" }
    }

    fun applyVideoSettings(height: Int, fps: Int, bitrateKbps: Int, publicLowData: Boolean) {
        command("/api/settings", mapOf(
            "videoHeight" to height.toString(),
            "videoFps" to fps.toString(),
            "videoBitrateKbps" to bitrateKbps.toString(),
            "publicLowData" to publicLowData.toString()
        )) { json ->
            status = parseStatus(json)
            message = if (publicLowData) "公网省流模式已启用" else "H.264视频设置已应用"
            if (liveEnabled && streamJob?.isActive == true) {
                scope.launch {
                    delay(1_200)
                    startStream()
                }
            }
        }
    }

    fun refocus() = command("/api/focus") { message = it.optString("message", "已重新对焦") }

    fun capture() = command("/api/capture") {
        message = it.optString("message", "已保存进度照片")
        scope.launch { delay(1_200); refreshMedia() }
    }

    fun setRecording(enabled: Boolean) = command(if (enabled) "/api/record/start" else "/api/record/stop") {
        message = it.optString("message", if (enabled) "正在开始录像" else "正在停止录像")
    }

    fun recordFiveSecondClip() {
        val selected = endpoint ?: return
        val api = PrintCamApi(selected)
        scope.launch {
            busy = true
            try {
                val started = api.json("/api/clip/start", mapOf("seconds" to "5"))
                val id = started.getString("id")
                message = "正在录制5秒短片"
                repeat(45) {
                    delay(1_000)
                    val job = api.json("/api/clip/status", mapOf("id" to id))
                    when (job.getString("status")) {
                        "ready" -> {
                            val name = job.getString("name")
                            message = "录制完成，正在下载"
                            download(api.mediaUrl("/media/clips/$name"), name)
                            refreshMedia()
                            return@launch
                        }
                        "error" -> throw IllegalStateException(job.optString("error", "录制失败"))
                        else -> message = "短片录制中 ${job.optInt("elapsed")} / 5 秒"
                    }
                }
                throw IllegalStateException("等待短片完成超时")
            } catch (error: Exception) {
                message = error.message ?: "短片录制失败"
            } finally {
                busy = false
            }
        }
    }

    fun download(item: MediaItem) = download(item.url, item.name)

    fun close() {
        h264Player?.stop()
        scope.coroutineContext[Job]?.cancel()
    }

    private fun command(path: String, parameters: Map<String, String> = emptyMap(),
                        after: (JSONObject) -> Unit = {}) {
        val selected = endpoint ?: run {
            message = "请先连接摄像头"
            return
        }
        scope.launch {
            busy = true
            try {
                val json = PrintCamApi(selected).json(path, parameters)
                after(json)
                refreshStatus(PrintCamApi(selected))
            } catch (error: Exception) {
                message = error.message ?: "操作失败"
            } finally {
                busy = false
            }
        }
    }

    private suspend fun refreshStatus(api: PrintCamApi) {
        try {
            val json = api.json("/api/status")
            val wasDisabled = status?.cameraEnabled == false
            status = parseStatus(json)
            online = true
            if (status?.cameraEnabled == false && (streamJob != null || frame != null)) {
                stopStream()
                message = "摄像头已关闭，服务保持在线"
            }
            if (wasDisabled && status?.cameraEnabled == true && liveEnabled && streamJob == null) startStream()
            if (message.startsWith("正在连接")) message = "连接正常"
        } catch (error: Exception) {
            if (online) Log.w("PrintCamViewer", "Camera status unavailable")
            online = false
            message = error.message ?: "摄像头离线"
        }
    }

    private fun parseStatus(json: JSONObject) = CameraStatus(
        fps = json.optInt("fps", 10),
        quality = json.optInt("quality", 72),
        timelapse = json.optInt("timelapse", 0),
        torch = json.optBoolean("torch", false),
        recording = json.optBoolean("recording", false),
        recordingAvailable = json.optBoolean("recordingAvailable", false),
        ecoMode = json.optBoolean("ecoMode", false),
        cameraEnabled = json.optBoolean("cameraEnabled", true),
        cameraControlAvailable = json.has("cameraEnabled") && !json.isNull("cameraEnabled"),
        autoLight = json.optBoolean("autoLight", true),
        ecoCaptureInProgress = json.optBoolean("ecoCaptureInProgress", false),
        h264Available = json.optBoolean("h264Available", false),
        videoWidth = json.optInt("videoWidth", 1280),
        videoHeight = json.optInt("videoHeight", 720),
        videoFps = json.optInt("videoFps", 15),
        videoBitrateKbps = json.optInt("videoBitrateKbps", 1600),
        publicLowDataMode = json.optBoolean("publicLowDataMode", false),
        h264Viewers = json.optInt("h264Viewers", 0),
        h264DroppedPackets = json.optLong("h264DroppedPackets", 0L),
        batteryPercent = if (json.isNull("batteryPercent")) null else json.optInt("batteryPercent").takeIf { it in 0..100 },
        batteryTemperatureC = if (json.isNull("batteryTemperatureC")) null else json.optDouble("batteryTemperatureC").takeIf { it.isFinite() },
        batteryCharging = if (json.isNull("batteryCharging")) null else json.optBoolean("batteryCharging"),
        batteryFull = if (json.isNull("batteryFull")) null else json.optBoolean("batteryFull"),
        lastError = json.optString("lastError", "")
    )

    private suspend fun media(api: PrintCamApi, listPath: String, mediaPath: String): List<MediaItem> {
        val array = api.json(listPath).optJSONArray("items") ?: JSONArray()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val name = item.getString("name")
                add(MediaItem(name, item.optString("time"), item.optLong("bytes"),
                    api.mediaUrl("$mediaPath$name")))
            }
        }
    }

    private fun loadBookmarks() {
        try {
            val array = JSONArray(preferences.getString("items", "[]"))
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val url = if (item.has("connectionUrl")) item.getString("connectionUrl") else {
                    val base = item.getString("baseUrl").trimEnd('/')
                    "$base/?token=${item.optString("token")}"
                }
                val endpoint = CameraEndpoint(item.getString("name"), url)
                if (endpoint.isValid()) bookmarks += endpoint
            }
        } catch (_: Exception) {
            bookmarks.clear()
        }
    }

    private fun persistBookmarks() {
        val array = JSONArray()
        bookmarks.forEach {
            array.put(JSONObject().put("name", it.name).put("connectionUrl", it.connectionUrl))
        }
        preferences.edit().putString("items", array.toString()).apply()
    }

    private fun <T> androidx.compose.runtime.snapshots.SnapshotStateList<T>.replaceWith(values: List<T>) {
        clear(); addAll(values)
    }
}






