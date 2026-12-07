package com.codex.printcam

import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import android.content.res.Configuration
import android.widget.MediaController
import android.widget.VideoView
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.ui.viewinterop.AndroidView
import java.util.Locale

class ViewerActivity : ComponentActivity() {
    private lateinit var controller: ViewerController

    private val scanner = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.getStringExtra(QrScannerActivity.RESULT_URL)?.let {
                val host = Uri.parse(it).host.orEmpty()
                controller.saveAndConnect(if (host.isBlank()) "扫码摄像头" else "摄像头-$host", it)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = ViewerController(applicationContext, ::download)
        intent.getStringExtra("connectionUrl")?.let {
            controller.saveAndConnect(intent.getStringExtra("name") ?: "本机摄像头", it)
        }
        setContent {
            PrintCamTheme {
                ViewerScreen(controller) {
                    scanner.launch(Intent(this, QrScannerActivity::class.java))
                }
            }
        }
    }

    private fun download(url: String, suggestedName: String) {
        try {
            val uri = Uri.parse(url)
            if (uri.host.isNullOrBlank() || !uri.host.equals(controller.endpoint?.host, true)) {
                throw SecurityException("下载地址与当前摄像头不一致")
            }
            val name = suggestedName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .let { if (it.lowercase(Locale.US).endsWith(".mp4")) it else "$it.mp4" }
            val request = DownloadManager.Request(uri).setTitle(name).setDescription("PrintCam视频")
                .setMimeType("video/mp4")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_MOVIES,
                    "PrintCamDownloads/$name")
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
            Toast.makeText(this, "视频已进入下载队列", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Toast.makeText(this, "下载失败：${error.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        controller.close()
        super.onDestroy()
    }
}

private val MiuiBlue = Color(0xFF0A84FF)
private val MiuiGreen = Color(0xFF32C86E)
private val MiuiBackground = Color(0xFFF5F5F7)
private val MiuiInk = Color(0xFF202124)
private val MiuiMuted = Color(0xFF777A80)
private enum class ViewerTab { Monitor, Control, Timeline, Video, Settings }

private val viewerTabSpecs = listOf(
    Triple(ViewerTab.Monitor, "监控", Icons.Rounded.Home),
    Triple(ViewerTab.Control, "控制", Icons.Rounded.TouchApp),
    Triple(ViewerTab.Timeline, "时间线", Icons.Rounded.PhotoLibrary),
    Triple(ViewerTab.Video, "视频", Icons.Rounded.SmartDisplay),
    Triple(ViewerTab.Settings, "设置", Icons.Rounded.Settings)
)

@Composable
private fun PrintCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(lightColorScheme(primary = MiuiBlue, secondary = MiuiGreen,
        background = MiuiBackground, surface = Color.White,
        onBackground = MiuiInk, onSurface = MiuiInk), content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ViewerScreen(controller: ViewerController, onScan: () -> Unit) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    var tab by rememberSaveable { mutableStateOf(ViewerTab.Monitor) }
    var showConnections by rememberSaveable { mutableStateOf(false) }
    var fullPhotoIndex by remember { mutableStateOf<Int?>(null) }
    var fullLive by remember { mutableStateOf(false) }
    var playingVideo by remember { mutableStateOf<MediaItem?>(null) }

    val selectTab: (ViewerTab) -> Unit = { selected ->
        tab = selected
        if (selected == ViewerTab.Timeline || selected == ViewerTab.Video) controller.refreshMedia()
    }

    val tabContent: @Composable () -> Unit = {
        when (tab) {
            ViewerTab.Monitor -> MonitorScreen(controller) { fullLive = true }
            ViewerTab.Control -> ControlScreen(controller)
            ViewerTab.Timeline -> TimelineScreen(controller) { fullPhotoIndex = it }
            ViewerTab.Video -> VideoScreen(controller) { playingVideo = it }
            ViewerTab.Settings -> SettingsScreen(controller)
        }
    }

    if (isLandscape) {
        Row(Modifier.fillMaxSize().background(MiuiBackground)) {
            NavigationRail(containerColor = Color.White,
                header = {
                    IconButton({ showConnections = true }, Modifier.clip(CircleShape)
                        .background(MiuiBlue.copy(.11f))) {
                        Icon(Icons.Rounded.Devices, "连接设备", tint = MiuiBlue)
                    }
                }) {
                viewerTabSpecs.forEach { (item, label, icon) ->
                    NavigationRailItem(selected = tab == item, onClick = { selectTab(item) },
                        icon = { Icon(icon, null) }, label = { Text(label) })
                }
            }
            Column(Modifier.weight(1f)) {
                CompactHeader(controller) { showConnections = true }
                Box(Modifier.weight(1f)) { tabContent() }
            }
        }
    } else {
        Scaffold(containerColor = MiuiBackground,
            topBar = { CompactHeader(controller) { showConnections = true } },
            bottomBar = {
                NavigationBar(containerColor = Color.White, tonalElevation = 0.dp) {
                    viewerTabSpecs.forEach { (item, label, icon) ->
                        NavigationBarItem(selected = tab == item, onClick = { selectTab(item) },
                            icon = { Icon(icon, null) }, label = { Text(label) })
                    }
                }
            }) { inset ->
            Box(Modifier.fillMaxSize().padding(inset)) { tabContent() }
        }
    }
    if (showConnections) {
        ModalBottomSheet({ showConnections = false }, containerColor = MiuiBackground,
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)) {
            ConnectionSheet(controller, onScan = { showConnections = false; onScan() },
                onDone = { showConnections = false })
        }
    }
    fullPhotoIndex?.let { initial ->
        FullPhotoDialog(controller.timeline.toList(), initial) { fullPhotoIndex = null }
    }
    if (fullLive) FullLiveDialog(controller) { fullLive = false }
    playingVideo?.let { item ->
        VideoPlayerDialog(item) { playingVideo = null }
    }
}

@Composable
private fun CompactHeader(controller: ViewerController, onConnection: () -> Unit) {
    Surface(color = MiuiBackground) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("打印监控", fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Text(controller.endpoint?.name ?: "未连接摄像头", color = MiuiMuted, fontSize = 13.sp)
            }
            StatusPill(controller); Spacer(Modifier.width(5.dp))
            IconButton(onConnection, Modifier.clip(CircleShape).background(MiuiBlue.copy(.11f))) {
                Icon(Icons.Rounded.Devices, "连接设备", tint = MiuiBlue)
            }
        }
    }
}

@Composable
private fun StatusPill(controller: ViewerController) {
    val (text, color) = when {
        !controller.online -> "离线" to Color(0xFFFF5A5F)
        controller.status?.cameraEnabled == false -> "已关闭" to MiuiMuted
        controller.status?.ecoMode == true -> "省电" to MiuiGreen
        else -> "在线" to MiuiBlue
    }
    Row(Modifier.clip(RoundedCornerShape(50)).background(color.copy(.12f))
        .padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color)); Spacer(Modifier.width(5.dp))
        Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MonitorScreen(controller: ViewerController, onOpenLive: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { LiveCard(controller, onOpenLive) }
        item {
            MiuiCard("远程摄像头", Icons.Rounded.PhotoCamera) {
                SettingSwitch("摄像头开关", if (controller.online && controller.status?.cameraControlAvailable == false) "摄像头手机需要更新版本" else "关闭后停止采集、拍照及定时拍照；服务仍在线，可远程开启", controller.status?.cameraEnabled == true,
                    enabled = controller.online && !controller.busy && controller.status?.cameraControlAvailable == true) { controller.setCameraEnabled(it) }
            }
        }
        item {
            MiuiCard("摄像头手机状态", Icons.Rounded.Devices) {
                val device = controller.status.takeIf { controller.online }
                val power = when {
                    device?.batteryFull == true -> "已充满"
                    device?.batteryCharging == true -> "充电中"
                    device?.batteryCharging == false -> "未充电"
                    else -> "未知"
                }
                val level = device?.batteryPercent?.let { "$it%" } ?: "未知"
                val temperature = device?.batteryTemperatureC?.let { String.format(java.util.Locale.getDefault(), "%.1f°C", it) } ?: "未知"
                Text("电量：$level  ·  $power", fontSize = 15.sp)
                Text("电池温度：$temperature", color = MiuiMuted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                if (!controller.online) Text("摄像头离线，状态不可用", color = MiuiMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
        item {
            MiuiCard("实时视频", Icons.Rounded.Stream) {
                SettingSwitch("传输实时画面", if (controller.liveEnabled) "本机接收实时视频；摄像头关闭时无画面" else "仅停止本机接收，不关闭远程摄像头", controller.liveEnabled) {
                    controller.applyLiveEnabled(it)
                }
            }
        }
        item { Surface(shape = RoundedCornerShape(20.dp), color = Color.White) {
            Text(controller.message, color = if (controller.online) MiuiMuted else Color(0xFFFF5A5F),
                fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(14.dp))
        } }
    }
}

@Composable
private fun TimelineScreen(controller: ViewerController, openPhoto: (Int) -> Unit) {
    LazyVerticalGrid(GridCells.Fixed(2), contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("进度照片", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    Text("点击全屏，双指缩放和拖动", color = MiuiMuted, fontSize = 12.sp)
                }
                IconButton(controller::refreshMedia) { Icon(Icons.Rounded.Refresh, "刷新") }
            }
        }
        if (controller.timeline.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyCard("暂无进度照片") }
        itemsIndexed(controller.timeline, key = { _, item -> item.name }) { index, item ->
            PhotoTile(item) { openPhoto(index) }
        }
    }
}

@Composable
private fun ControlScreen(controller: ViewerController) {
    val status = controller.status ?: CameraStatus()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            MiuiCard("快捷操作", Icons.Rounded.PhotoCamera) {
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    QuickAction("拍照", Icons.Rounded.PhotoCamera, Modifier.weight(1f), true, controller::capture)
                    QuickAction("对焦", Icons.Rounded.CenterFocusStrong, Modifier.weight(1f), !status.ecoMode, controller::refocus)
                    QuickAction("补光", Icons.Rounded.FlashOn, Modifier.weight(1f), !status.ecoMode) {
                        controller.applySettings(status.fps, status.quality, status.timelapse,
                            !status.torch, status.ecoMode)
                    }
                    QuickAction("5秒短片", Icons.Rounded.CloudDownload, Modifier.weight(1f),
                        controller.online && !status.recording && !controller.busy,
                        controller::recordFiveSecondClip)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 10.dp)) {
                    Button({ controller.setRecording(true) },
                        enabled = !status.ecoMode && status.recordingAvailable && !status.recording,
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(18.dp)) {
                        Icon(Icons.Rounded.Videocam, null); Spacer(Modifier.width(5.dp)); Text("开始录像")
                    }
                    OutlinedButton({ controller.setRecording(false) }, enabled = status.recording,
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(18.dp)) {
                        Icon(Icons.Rounded.VideocamOff, null); Spacer(Modifier.width(5.dp)); Text("停止")
                    }
                }
            }
        }
        item { Surface(shape = RoundedCornerShape(20.dp), color = Color.White) {
            Text("拍照、对焦、补光与录像都会保存到时间线和视频页",
                color = MiuiMuted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(14.dp))
        } }
    }
}

@Composable
private fun VideoScreen(controller: ViewerController, play: (MediaItem) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("监控视频", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    Text("点击在线播放，或下载到本地", color = MiuiMuted, fontSize = 12.sp)
                }
                IconButton(controller::refreshMedia) { Icon(Icons.Rounded.Refresh, "刷新") }
            }
        }
        item { MediaListCard("5秒短片", controller.clips, play) }
        item { MediaListCard("手动录像", controller.recordings, play) }
        if (controller.clips.isEmpty() && controller.recordings.isEmpty()) {
            item { EmptyCard("暂无视频，可在监控页录像或录制5秒短片") }
        }
    }
}

@Composable
private fun FullLiveDialog(controller: ViewerController, close: () -> Unit) {
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (controller.liveEnabled) H264Surface(controller, Modifier.fillMaxSize())
            if (!controller.h264Active) controller.frame?.let {
                Image(it.asImageBitmap(), "全屏打印机画面",
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } ?: Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(if (controller.status?.ecoMode == true) Icons.Rounded.Eco else Icons.Rounded.PhotoCamera,
                        null, tint = Color.White.copy(.72f), modifier = Modifier.size(46.dp))
                    Spacer(Modifier.height(8.dp))
                    Text(if (controller.status?.ecoMode == true) "省电模式 · 等待定时照片" else "等待实时画面",
                        color = Color.White.copy(.72f))
            }
            Row(Modifier.align(Alignment.TopCenter).padding(top = 20.dp)
                .clip(RoundedCornerShape(50)).background(Color.Black.copy(.58f))
                .padding(horizontal = 13.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape)
                    .background(if (controller.online) MiuiGreen else Color(0xFFFF5A5F)))
                Spacer(Modifier.width(6.dp))
                Text(controller.endpoint?.name ?: "未连接", color = Color.White,
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            IconButton(close, Modifier.align(Alignment.TopEnd).padding(18.dp).clip(CircleShape)
                .background(Color.Black.copy(.58f))) {
                Icon(Icons.Rounded.Close, "关闭", tint = Color.White)
            }
            if (controller.h264Active) LiveStatsPill(controller, Modifier.align(Alignment.BottomStart))
            Text(controller.message, color = Color.White.copy(.8f), fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp)
                    .background(Color.Black.copy(.45f)).padding(horizontal = 18.dp, vertical = 9.dp))
        }
    }
}

@Composable
private fun VideoPlayerDialog(item: MediaItem, close: () -> Unit) {
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { context ->
                VideoView(context).apply {
                    val media = MediaController(context)
                    media.setAnchorView(this)
                    setMediaController(media)
                    setVideoPath(item.url)
                    setOnPreparedListener { it.isLooping = false; start() }
                }
            }, modifier = Modifier.fillMaxSize())
            IconButton(close, Modifier.align(Alignment.TopEnd).padding(18.dp).clip(CircleShape)
                .background(Color.Black.copy(.58f))) {
                Icon(Icons.Rounded.Close, "关闭", tint = Color.White)
            }
            Text(item.time, color = Color.White, modifier = Modifier.align(Alignment.BottomStart)
                .padding(18.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(.58f))
                .padding(horizontal = 14.dp, vertical = 7.dp))
        }
    }
}

@Composable
private fun SettingsScreen(controller: ViewerController) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { ControlCard(controller) }
        item { VideoSettingsCard(controller) }
        item { MiuiCard("运行说明", Icons.Rounded.Eco) {
            Text("省电模式关闭持续摄像头，只在定时点临时开启后摄拍一张。实时视频、对焦、补光和录像会暂停。",
                color = MiuiMuted, fontSize = 14.sp, lineHeight = 21.sp)
        } }
    }
}

@Composable
private fun LiveCard(controller: ViewerController, onOpenLive: () -> Unit) {
    Card(onClick = { onOpenLive() }, modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(27.dp), colors = CardDefaults.cardColors(Color(0xFF111214)),
        elevation = CardDefaults.cardElevation(1.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16 / 9f), contentAlignment = Alignment.Center) {
            if (controller.liveEnabled) H264Surface(controller, Modifier.fillMaxSize())
            if (!controller.h264Active) controller.frame?.let {
                Image(it.asImageBitmap(), "打印机画面",
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } ?: Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(when {
                        controller.status?.cameraEnabled == false -> Icons.Rounded.VideocamOff
                        controller.status?.ecoMode == true -> Icons.Rounded.Eco
                        !controller.liveEnabled -> Icons.Rounded.VideocamOff
                        else -> Icons.Rounded.PhotoCamera
                    }, null, tint = Color.White.copy(.72f), modifier = Modifier.size(40.dp))
                    Spacer(Modifier.height(7.dp)); Text(when {
                        controller.status?.cameraEnabled == false -> "摄像头已关闭"
                        controller.status?.ecoMode == true -> "等待定时照片"
                        !controller.liveEnabled -> "实时视频已关闭"
                        else -> "等待实时画面"
                    }, color = Color.White.copy(.72f))
            }
            if (controller.status?.ecoMode == true) Text("省电模式", color = MiuiGreen, fontSize = 12.sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                    .clip(RoundedCornerShape(50)).background(Color.Black.copy(.55f))
                    .padding(horizontal = 10.dp, vertical = 5.dp))
            if (controller.status?.publicLowDataMode == true) Text("公网省流", color = Color.White,
                fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                    .clip(RoundedCornerShape(50)).background(MiuiBlue.copy(.78f))
                    .padding(horizontal = 9.dp, vertical = 5.dp))
            if (controller.h264Active || controller.frame != null) Text("点击全屏", color = Color.White, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)
                    .clip(RoundedCornerShape(50)).background(Color.Black.copy(.5f))
                    .padding(horizontal = 10.dp, vertical = 5.dp))
            if (controller.h264Active) LiveStatsPill(controller, Modifier.align(Alignment.TopStart))
        }
    }
}

@Composable
private fun LiveStatsPill(controller: ViewerController, modifier: Modifier = Modifier) {
    val stats = controller.liveStats
    val serverDrops = controller.status?.h264DroppedPackets ?: 0L
    Text(
        "${stats.width}×${stats.height}  ${stats.renderFps}fps  ${stats.bitrateKbps}kbps\n" +
            "延迟 ${stats.latencyMs}ms  丢帧 ${stats.droppedFrames + serverDrops}",
        color = Color.White,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        modifier = modifier.padding(10.dp).clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(.56f)).padding(horizontal = 9.dp, vertical = 6.dp)
    )
}

@Composable
private fun H264Surface(controller: ViewerController, modifier: Modifier = Modifier) {
    var surfaceView by remember { mutableStateOf<SurfaceView?>(null) }
    val callback = remember(controller) {
        object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                controller.attachVideoSurface(holder.surface)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                controller.attachVideoSurface(holder.surface)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                controller.detachVideoSurface(holder.surface)
            }
        }
    }
    DisposableEffect(controller) {
        onDispose {
            surfaceView?.holder?.let { holder ->
                if (holder.surface.isValid) controller.detachVideoSurface(holder.surface)
                holder.removeCallback(callback)
            }
        }
    }
    AndroidView(factory = { context ->
        SurfaceView(context).also { view ->
            surfaceView = view
            view.holder.addCallback(callback)
        }
    }, modifier = modifier)
}

@Composable
private fun QuickAction(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier, enabled: Boolean, action: () -> Unit) {
    Surface(action, modifier, enabled, RoundedCornerShape(18.dp),
        color = if (enabled) MiuiBlue.copy(.09f) else Color(0xFFF1F1F3)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 12.dp)) {
            Icon(icon, null, tint = if (enabled) MiuiBlue else MiuiMuted, modifier = Modifier.size(23.dp))
            Spacer(Modifier.height(5.dp)); Text(label, fontSize = 11.sp, color = if (enabled) MiuiInk else MiuiMuted)
        }
    }
}

@Composable
private fun PhotoTile(item: MediaItem, open: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = open), RoundedCornerShape(20.dp),
        CardDefaults.cardColors(Color.White), CardDefaults.cardElevation(1.dp)) {
        Column {
            AsyncImage(item.url, item.time, Modifier.fillMaxWidth().aspectRatio(4 / 3f)
                .background(Color(0xFFEEEEF1)), contentScale = ContentScale.Crop)
            Text(item.time, color = MiuiMuted, fontSize = 11.sp, modifier = Modifier.padding(9.dp))
        }
    }
}

@Composable private fun EmptyCard(text: String) {
    Surface(shape = RoundedCornerShape(22.dp), color = Color.White, modifier = Modifier.fillMaxWidth()) {
        Text(text, color = MiuiMuted, modifier = Modifier.padding(24.dp))
    }
}

@Composable
private fun ConnectionSheet(controller: ViewerController, onScan: () -> Unit, onDone: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }; var link by rememberSaveable { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("连接设备", fontSize = 27.sp, fontWeight = FontWeight.Bold); Text("扫码最快，也可以粘贴完整连接链接", color = MiuiMuted) }
        item { Button(onScan, Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
            Icon(Icons.Rounded.QrCodeScanner, null); Spacer(Modifier.width(7.dp)); Text("扫描二维码")
        } }
        if (controller.bookmarks.isNotEmpty()) {
            item { Text("已保存设备", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp)) }
            items(controller.bookmarks.size) { index ->
                val endpoint = controller.bookmarks[index]
                Surface({ controller.connect(endpoint); onDone() }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = Color.White) {
                    Row(Modifier.padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Devices, null, tint = MiuiBlue); Spacer(Modifier.width(10.dp))
                        Text(endpoint.name, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        item {
            OutlinedTextField(name, { name = it }, label = { Text("设备名称") }, singleLine = true,
                shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(link, { link = it }, label = { Text("完整连接链接") }, singleLine = true,
                shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth())
            FilledTonalButton({ controller.saveAndConnect(name, link); onDone() },
                Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(18.dp)) {
                Icon(Icons.Rounded.Save, null); Spacer(Modifier.width(6.dp)); Text("保存并连接")
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FullPhotoDialog(entries: List<MediaItem>, initialIndex: Int, close: () -> Unit) {
    if (entries.isEmpty()) return
    val safeInitial = initialIndex.coerceIn(0, entries.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeInitial) { entries.size }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                ZoomablePhoto(entries[page])
            }
            Row(Modifier.align(Alignment.TopCenter).padding(top = 20.dp)
                .clip(RoundedCornerShape(50)).background(Color.Black.copy(.58f))
                .padding(horizontal = 13.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${pagerState.currentPage + 1} / ${entries.size}", color = Color.White,
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            IconButton(close, Modifier.align(Alignment.TopEnd).padding(18.dp).clip(CircleShape)
                .background(Color.Black.copy(.58f))) {
                Icon(Icons.Rounded.Close, "关闭", tint = Color.White)
            }
            Text(entries.getOrNull(pagerState.currentPage)?.time.orEmpty(), color = Color.White,
                modifier = Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(.58f))
                    .padding(horizontal = 18.dp, vertical = 9.dp))
        }
    }
}

@Composable
private fun ZoomablePhoto(item: MediaItem) {
    var scale by remember(item.url) { mutableFloatStateOf(1f) }
    var offset by remember(item.url) { mutableStateOf(Offset.Zero) }
    AsyncImage(item.url, "放大的进度照片", modifier = Modifier.fillMaxSize()
        .pointerInput(item.url) {
            awaitEachGesture {
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.count { it.pressed }
                    if (pressed == 0) break
                    if (pressed >= 2 || scale > 1.01f) {
                        val next = (scale * event.calculateZoom()).coerceIn(1f, 6f)
                        scale = next
                        offset = if (next <= 1.01f) Offset.Zero else offset + event.calculatePan()
                        event.changes.forEach { it.consume() }
                    }
                }
            }
        }.graphicsLayer {
            scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
        }, contentScale = ContentScale.Fit)
}

@Composable
private fun ControlCard(controller: ViewerController) {
    val remote = controller.status ?: CameraStatus()
    var fps by remember { mutableFloatStateOf(remote.fps.toFloat()) }; var quality by remember { mutableFloatStateOf(remote.quality.toFloat()) }
    var interval by remember { mutableIntStateOf(remote.timelapse) }; var torch by remember { mutableStateOf(remote.torch) }; var eco by remember { mutableStateOf(remote.ecoMode) }
    var autoLight by remember { mutableStateOf(remote.autoLight) }
    LaunchedEffect(remote) { fps = remote.fps.toFloat(); quality = remote.quality.toFloat(); interval = remote.timelapse; torch = remote.torch; eco = remote.ecoMode; autoLight = remote.autoLight }
    MiuiCard("摄像头设置", if (eco) Icons.Rounded.Eco else Icons.Rounded.Tune) {
        SettingSwitch("省电定时拍照", "间隔期间关闭后摄", eco) {
            eco = it; if (it && interval == 0) interval = 60
            controller.applySettings(fps.toInt(), quality.toInt(), interval, false, it, autoLight)
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Color(0xFFE8E8EC))
        SettingSwitch("自动补光", "低照度拍照自动闪光，录像临时开启手电筒", autoLight) {
            autoLight = it
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Color(0xFFE8E8EC))
        Text("拍照间隔", fontWeight = FontWeight.SemiBold); IntervalSelector(interval) { interval = it }
        if (!eco) {
            Text("目标帧率 ${fps.toInt()} fps", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp)); Slider(fps, { fps = it }, valueRange = 1f..20f, steps = 18)
            Text("JPEG质量 ${quality.toInt()}", fontWeight = FontWeight.SemiBold); Slider(quality, { quality = it }, valueRange = 30f..95f)
            SettingSwitch("闪光灯", "不建议长时间开启", torch) { torch = it }
        }
        Button({ controller.applySettings(fps.toInt(), quality.toInt(), interval, torch, eco, autoLight) },
            Modifier.fillMaxWidth().padding(top = 12.dp), shape = RoundedCornerShape(18.dp)) { Text("应用设置") }
        remote.lastError.takeIf { it.isNotBlank() }?.let { Text(it, color = Color(0xFFFF5A5F), fontSize = 12.sp, modifier = Modifier.padding(top = 9.dp)) }
    }
}

@Composable
private fun VideoSettingsCard(controller: ViewerController) {
    val remote = controller.status ?: CameraStatus()
    var height by remember { mutableIntStateOf(remote.videoHeight) }
    var videoFps by remember { mutableFloatStateOf(remote.videoFps.toFloat()) }
    var bitrate by remember { mutableFloatStateOf(remote.videoBitrateKbps.toFloat()) }
    var publicMode by remember { mutableStateOf(remote.publicLowDataMode) }
    LaunchedEffect(remote) {
        height = remote.videoHeight
        videoFps = remote.videoFps.toFloat()
        bitrate = remote.videoBitrateKbps.toFloat()
        publicMode = remote.publicLowDataMode
    }
    MiuiCard("H.264实时视频", Icons.Rounded.HighQuality) {
        SettingSwitch("公网省流模式", "360p · 8 fps · 600 Kbps，适合免费内网穿透", publicMode) {
            publicMode = it
            if (it) {
                height = 360; videoFps = 8f; bitrate = 600f
                controller.applyVideoSettings(height, videoFps.toInt(), bitrate.toInt(), true)
            } else {
                controller.applyVideoSettings(height, videoFps.toInt(), bitrate.toInt(), false)
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Color(0xFFE8E8EC))
        Text("视频分辨率", fontWeight = FontWeight.SemiBold)
        VideoResolutionSelector(height, publicMode) { height = it }
        Text("H.264帧率 ${videoFps.toInt()} fps", fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 14.dp))
        Slider(videoFps, { videoFps = it },
            valueRange = if (publicMode) 8f..10f else 5f..20f,
            steps = if (publicMode) 1 else 14)
        Text("目标码率 ${bitrate.toInt()} Kbps", fontWeight = FontWeight.SemiBold)
        Slider(bitrate, { bitrate = it },
            valueRange = if (publicMode) 500f..800f else 300f..4000f,
            steps = if (publicMode) 2 else 36)
        Text(when {
            publicMode -> "公网省流：360p/480p · 8–10 fps · 500–800 Kbps"
            height == 360 -> "建议码率：500–800 Kbps"
            height == 480 -> "建议码率：800–1400 Kbps"
            else -> "建议码率：1400–2500 Kbps"
        }, color = MiuiMuted, fontSize = 12.sp)
        Button({
            controller.applyVideoSettings(height, videoFps.toInt(), bitrate.toInt(), publicMode)
        }, Modifier.fillMaxWidth().padding(top = 12.dp),
            shape = RoundedCornerShape(18.dp)) { Text("应用H.264设置") }
    }
}

@Composable
private fun VideoResolutionSelector(selected: Int, publicMode: Boolean, onSelect: (Int) -> Unit) {
    val choices = if (publicMode) {
        listOf(360 to "360p 省流", 480 to "480p 标清")
    } else {
        listOf(360 to "360p 省流", 480 to "480p 标清", 720 to "720p 高清")
    }
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.padding(top = 7.dp)) {
        OutlinedButton({ expanded = true },
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
            Text(choices.firstOrNull { it.first == selected }?.second ?: "${selected}p",
                Modifier.weight(1f))
            Icon(Icons.Rounded.ExpandMore, null)
        }
        DropdownMenu(expanded, { expanded = false }) {
            choices.forEach { choice ->
                DropdownMenuItem({ Text(choice.second) }, {
                    expanded = false; onSelect(choice.first)
                })
            }
        }
    }
}

@Composable
private fun MediaListCard(title: String, entries: List<MediaItem>, download: (MediaItem) -> Unit) {
    MiuiCard(title, Icons.Rounded.CloudDownload) {
        if (entries.isEmpty()) Text("暂无内容", color = MiuiMuted)
        entries.take(12).forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider(color = Color(0xFFE8E8EC))
            Row(Modifier.fillMaxWidth().clickable { download(item) }.padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(item.time, fontWeight = FontWeight.Medium); Text(String.format(Locale.getDefault(), "%.1f MB", item.bytes / 1048576.0), color = MiuiMuted, fontSize = 12.sp) }
                Icon(Icons.Rounded.CloudDownload, "下载", tint = MiuiBlue)
            }
        }
    }
}

@Composable
private fun MiuiCard(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), RoundedCornerShape(26.dp), CardDefaults.cardColors(Color.White), CardDefaults.cardElevation(1.dp)) {
        Column(Modifier.padding(17.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(13.dp)).background(MiuiBlue.copy(.11f)), contentAlignment = Alignment.Center) { Icon(icon, null, tint = MiuiBlue, modifier = Modifier.size(21.dp)) }
                Spacer(Modifier.width(10.dp)); Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(13.dp)); content()
        }
    }
}

@Composable
private fun SettingSwitch(title: String, subtitle: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, fontWeight = FontWeight.SemiBold); Text(subtitle, color = MiuiMuted, fontSize = 12.sp) }
        Switch(checked, onChange, enabled = enabled)
    }
}

@Composable
private fun IntervalSelector(selected: Int, onSelect: (Int) -> Unit) {
    val choices = listOf(0 to "关闭", 10 to "10秒", 30 to "30秒", 60 to "1分钟", 300 to "5分钟", 600 to "10分钟", 1800 to "30分钟", 3600 to "1小时")
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.padding(top = 7.dp)) {
        OutlinedButton({ expanded = true }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
            Text(choices.firstOrNull { it.first == selected }?.second ?: "${selected}秒", Modifier.weight(1f)); Icon(Icons.Rounded.ExpandMore, null)
        }
        DropdownMenu(expanded, { expanded = false }) { choices.forEach { choice -> DropdownMenuItem({ Text(choice.second) }, { expanded = false; onSelect(choice.first) }) } }
    }
}













