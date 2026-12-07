package com.codex.printcam;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.AlarmManager;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.BatteryManager;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Size;
import android.util.Range;
import android.util.Log;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.FocusMeteringAction;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.MeteringPoint;
import androidx.camera.core.Preview;
import androidx.camera.core.SurfaceOrientedMeteringPointFactory;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.video.FallbackStrategy;
import androidx.camera.video.FileOutputOptions;
import androidx.camera.video.PendingRecording;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.Recorder;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.VideoRecordEvent;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LifecycleService;

import com.google.common.util.concurrent.ListenableFuture;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class CameraStreamService extends LifecycleService implements MjpegHttpServer.Control, SensorEventListener {
    private static final String LOG_TAG = "PrintCamService";
    public static final int PORT = 8080;
    private static final String CHANNEL_ID = "printcam_camera";
    private static final int NOTIFICATION_ID = 2108;
    private static final String PREFS = "printcam_security";
    private static final long TIMELINE_RETENTION_MS = 10 * 60 * 1000L;

    public static volatile boolean RUNNING = false;
    public static volatile String LAST_ERROR = "";

    private final FrameStore frameStore = new FrameStore();
    private final H264StreamStore h264Store = new H264StreamStore();
    private final ExecutorService cameraExecutor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicLong lastAnalyzedNanos = new AtomicLong();
    private final AtomicBoolean ecoCaptureInProgress = new AtomicBoolean();
    private final AtomicBoolean photoCaptureInProgress = new AtomicBoolean();
    private final AtomicInteger cameraModeGeneration = new AtomicInteger();

    private StreamSettings settings;
    private MjpegHttpServer server;
    private ProcessCameraProvider cameraProvider;
    private ImageAnalysis imageAnalysis;
    private Preview h264Preview;
    private H264Encoder h264Encoder;
    private Surface h264EncoderSurface;
    private VideoCapture<Recorder> videoCapture;
    private Camera camera;
    private Recording activeRecording;
    private volatile boolean recording;
    private volatile boolean recordingAvailable;
    private volatile boolean recordingStarting;
    private volatile String activeSessionId = "";
    private volatile String autoTorchSessionId = "";
    private volatile ClipJob lastClipJob;
    private volatile long lastTimelapseAt;
    private volatile long lastTimelinePruneAt;
    private volatile long lastCameraRecoveryAt;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private SensorManager sensorManager;
    private Sensor lightSensor;
    private volatile float ambientLux = Float.NaN;

    @Override
    public void onCreate() {
        super.onCreate();
        RUNNING = true;
        LAST_ERROR = "";
        settings = new StreamSettings(this);
        Log.i(LOG_TAG, "Camera service starting; camera enabled=" + settings.isCameraEnabled());
        startForegroundSafely();
        acquireLocks();
        sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
        lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT);
        if (lightSensor != null) sensorManager.registerListener(this, lightSensor, SensorManager.SENSOR_DELAY_NORMAL);
        startHttpServer();
        initializeCamera();
        scheduler.scheduleWithFixedDelay(this::timelapseTick, 1, 1, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(this::longRunWatchdogTick, 30, 15, TimeUnit.SECONDS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);
        return Service.START_STICKY;
    }

    @Override
    public IBinder onBind(@NonNull Intent intent) {
        return super.onBind(intent);
    }

    private void startForegroundSafely() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                    "PrintCam 摄像头服务", NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, CameraActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("PrintCam 正在监控")
                .setContentText("端口 " + PORT + " · 点击查看地址与令牌")
                .setOngoing(true)
                .setContentIntent(pendingIntent)
                .build();
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA : 0;
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type);
    }

    @SuppressLint("WakelockTimeout")
    private void acquireLocks() {
        PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PrintCam::Camera");
        wakeLock.acquire();
        WifiManager wifiManager = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        wifiLock = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PrintCam::Wifi");
        wifiLock.acquire();
    }

    private void startHttpServer() {
        try {
            server = new MjpegHttpServer(this, PORT, frameStore, h264Store, getToken(this), this);
            server.start(5000, false);
            Log.i(LOG_TAG, "HTTP server started");
        } catch (Exception error) {
            setError("HTTP服务启动失败：" + error.getMessage());
        }
    }

    private void initializeCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                cameraProvider = future.get();
                applyCameraMode();
            } catch (Exception error) {
                setError("摄像头初始化失败：" + error.getMessage());
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindCamera(boolean includeRecorder) {
        if (cameraProvider == null || !settings.isCameraEnabled()) return;
        cameraProvider.unbindAll();
        stopH264Encoder();
        h264Preview = null;
        try {
            int videoWidth = settings.getVideoWidth();
            int videoHeight = settings.getVideoHeight();
            h264Encoder = new H264Encoder(h264Store, videoWidth, videoHeight,
                    settings.getVideoFps(), settings.getVideoBitrateKbps());
            h264EncoderSurface = h264Encoder.start();
            buildH264Preview(videoWidth, videoHeight, true);
        } catch (Exception error) {
            stopH264Encoder();
            h264Preview = null;
            setError("H.264初始化失败，已保留兼容画面：" + error.getMessage());
        }
        imageAnalysis = new ImageAnalysis.Builder()
                .setTargetResolution(new Size(1280, 720))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build();
        imageAnalysis.setAnalyzer(cameraExecutor, image -> {
            try {
                long now = System.nanoTime();
                long interval = 1_000_000_000L / Math.max(1, settings.getFps());
                long previous = lastAnalyzedNanos.get();
                if (now - previous < interval || !lastAnalyzedNanos.compareAndSet(previous, now)) return;
                byte[] jpeg = JpegConverter.toJpeg(image, settings.getJpegQuality());
                if (jpeg != null && settings.isCameraEnabled()) frameStore.publish(jpeg);
            } catch (Exception error) {
                setError("图像转换失败：" + error.getMessage());
            } finally {
                image.close();
            }
        });

        CameraSelector selector = CameraSelector.DEFAULT_BACK_CAMERA;
        boolean bound = false;
        if (includeRecorder) {
            try {
                QualitySelector qualitySelector = QualitySelector.from(Quality.HD,
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.SD));
                Recorder recorder = new Recorder.Builder().setQualitySelector(qualitySelector).build();
                videoCapture = VideoCapture.withOutput(recorder);
                if (h264Preview != null) {
                    camera = cameraProvider.bindToLifecycle(this, selector,
                            h264Preview, imageAnalysis, videoCapture);
                } else {
                    camera = cameraProvider.bindToLifecycle(this, selector, imageAnalysis, videoCapture);
                }
                recordingAvailable = true;
                bound = true;
            } catch (Exception incompatible) {
                videoCapture = null;
                recordingAvailable = false;
                cameraProvider.unbindAll();
            }
        }
        if (!bound) {
            videoCapture = null;
            recordingAvailable = false;
            if (h264Preview != null) {
                try {
                    camera = cameraProvider.bindToLifecycle(this, selector, h264Preview, imageAnalysis);
                    if (includeRecorder) setError("此设备不支持边直播边录像，直播仍可使用");
                } catch (Exception frameRateFailure) {
                    cameraProvider.unbindAll();
                    try {
                        buildH264Preview(settings.getVideoWidth(), settings.getVideoHeight(), false);
                        camera = cameraProvider.bindToLifecycle(this, selector, h264Preview, imageAnalysis);
                        setError("设备不支持精确帧率限制，H.264画面已保留");
                    } catch (Exception liveFailure) {
                        cameraProvider.unbindAll();
                        stopH264Encoder();
                        h264Preview = null;
                        camera = cameraProvider.bindToLifecycle(this, selector, imageAnalysis);
                        setError("H.264预览绑定失败，已切换到兼容画面：" + liveFailure.getMessage());
                    }
                }
            } else {
                camera = cameraProvider.bindToLifecycle(this, selector, imageAnalysis);
            }
        }
        applyTorch(settings.isTorchEnabled());
    }

    private void buildH264Preview(int width, int height, boolean limitFrameRate) {
        Preview.Builder builder = new Preview.Builder()
                .setTargetResolution(new Size(width, height));
        if (limitFrameRate) {
            int fps = settings.getVideoFps();
            builder.setTargetFrameRate(new Range<>(fps, fps));
        }
        h264Preview = builder.build();
        Surface surface = h264EncoderSurface;
        h264Preview.setSurfaceProvider(cameraExecutor, request ->
                request.provideSurface(surface, cameraExecutor, result -> {}));
    }

    private void applyCameraMode() {
        Log.i(LOG_TAG, "Applying camera mode; enabled=" + settings.isCameraEnabled() + ", eco=" + settings.isEcoMode());
        cameraModeGeneration.incrementAndGet();
        if (cameraProvider == null) return;
        if (!settings.isCameraEnabled() || settings.isEcoMode()) {
            setHighPerformanceWifi(false);
            cameraProvider.unbindAll();
            stopH264Encoder();
            camera = null;
            imageAnalysis = null;
            h264Preview = null;
            videoCapture = null;
            recordingAvailable = false;
            settings.update(null, null, null, false, null, null);
            frameStore.clear();
            if (settings.isCameraEnabled()) requestEcoCapture();
        } else {
            setHighPerformanceWifi(true);
            bindCamera(true);
        }
    }

    private void stopH264Encoder() {
        H264Encoder current = h264Encoder;
        h264Encoder = null;
        h264EncoderSurface = null;
        if (current != null) current.stop();
    }

    private void setHighPerformanceWifi(boolean enabled) {
        if (wifiLock == null) return;
        if (enabled && !wifiLock.isHeld()) wifiLock.acquire();
        if (!enabled && wifiLock.isHeld()) wifiLock.release();
    }

    private void timelapseTick() {
        if (!settings.isCameraEnabled()) return;
        long now = System.currentTimeMillis();
        if (now - lastTimelinePruneAt >= 60_000L) {
            pruneOldTimelineFiles();
            lastTimelinePruneAt = now;
        }
        int seconds = settings.getTimelapseSeconds();
        if (seconds <= 0) return;
        if (now - lastTimelapseAt >= seconds * 1000L) {
            if (settings.isEcoMode()) {
                requestEcoCapture();
            } else {
                requestLivePhotoCapture();
            }
        }
    }

    private void longRunWatchdogTick() {
        if (!LongRunSettings.isEnabled(this) || settings == null || !settings.isCameraEnabled() || settings.isEcoMode()) return;
        if (h264Encoder == null || cameraProvider == null) return;
        long now = System.currentTimeMillis();
        long lastPacket = h264Store.lastPacketAt();
        if (lastPacket > 0 && now - lastPacket < 30_000L) return;
        if (now - lastCameraRecoveryAt < 60_000L) return;
        lastCameraRecoveryAt = now;
        setError("检测到摄像头画面停止，正在自动恢复");
        mainHandler.post(() -> {
            try {
                bindCamera(true);
                LAST_ERROR = "";
            } catch (Exception error) {
                setError("摄像头自动恢复失败：" + error.getMessage());
            }
        });
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (LongRunSettings.isEnabled(this)) {
            try {
                AlarmManager alarms = (AlarmManager) getSystemService(ALARM_SERVICE);
                Intent restart = new Intent(this, BootReceiver.class)
                        .setAction(BootReceiver.ACTION_RESTART);
                PendingIntent pending = PendingIntent.getBroadcast(this, 2109, restart,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + 5_000L, pending);
            } catch (Exception ignored) {
            }
        }
        super.onTaskRemoved(rootIntent);
    }

    private void requestLivePhotoCapture() {
        if (!settings.isCameraEnabled() || settings.isEcoMode() || !photoCaptureInProgress.compareAndSet(false, true)) return;
        boolean temporaryTorch = settings.isAutoLight() && !settings.isTorchEnabled()
                && shouldUseSupplementalLight() && camera != null
                && camera.getCameraInfo().hasFlashUnit();
        if (temporaryTorch) {
            mainHandler.post(() -> camera.getCameraControl().enableTorch(true));
        }
        scheduler.schedule(() -> {
            try {
                String result = saveLatestFrame();
                if (result != null) lastTimelapseAt = System.currentTimeMillis();
            } finally {
                if (temporaryTorch && camera != null && !settings.isTorchEnabled()) {
                    mainHandler.post(() -> camera.getCameraControl().enableTorch(false));
                }
                photoCaptureInProgress.set(false);
            }
        }, temporaryTorch ? 450 : 0, TimeUnit.MILLISECONDS);
    }

    private void requestEcoCapture() {
        if (!settings.isCameraEnabled() || !settings.isEcoMode() || cameraProvider == null
                || recording || recordingStarting
                || !ecoCaptureInProgress.compareAndSet(false, true)) return;
        final int generation = cameraModeGeneration.get();
        mainHandler.post(() -> startEcoCapture(generation));
    }

    private void startEcoCapture(int generation) {
        if (!settings.isCameraEnabled() || !settings.isEcoMode() || generation != cameraModeGeneration.get()) {
            ecoCaptureInProgress.set(false);
            return;
        }
        try {
            File directory = timelineDirectory();
            if (!directory.exists() && !directory.mkdirs()) throw new Exception("无法创建照片目录");
            File file = new File(directory, "shot_" + timestamp() + ".jpg");
            ImageCapture capture = new ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setTargetResolution(new Size(1280, 720))
                    .build();
            capture.setFlashMode(settings.isAutoLight()
                    ? ImageCapture.FLASH_MODE_AUTO : ImageCapture.FLASH_MODE_OFF);
            cameraProvider.unbindAll();
            camera = cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, capture);
            ImageCapture.OutputFileOptions output = new ImageCapture.OutputFileOptions.Builder(file).build();
            capture.takePicture(output, cameraExecutor, new ImageCapture.OnImageSavedCallback() {
                @Override public void onImageSaved(@NonNull ImageCapture.OutputFileResults results) {
                    try {
                        if (!settings.isCameraEnabled() || generation != cameraModeGeneration.get()) return;
                        byte[] bytes = readFile(file);
                        frameStore.publish(bytes);
                        lastTimelapseAt = System.currentTimeMillis();
                        pruneOldTimelineFiles();
                        trimDirectory(directory, 500);
                    } catch (Exception error) {
                        setError("读取省电照片失败：" + error.getMessage());
                    } finally {
                        finishEcoCapture(generation);
                    }
                }

                @Override public void onError(@NonNull ImageCaptureException exception) {
                    setError("省电拍照失败：" + exception.getMessage());
                    finishEcoCapture(generation);
                }
            });
        } catch (Exception error) {
            setError("省电拍照启动失败：" + error.getMessage());
            finishEcoCapture(generation);
        }
    }

    private void finishEcoCapture(int generation) {
        mainHandler.post(() -> {
            if (settings.isEcoMode() && generation == cameraModeGeneration.get()
                    && cameraProvider != null) {
                cameraProvider.unbindAll();
                camera = null;
            }
            ecoCaptureInProgress.set(false);
        });
    }

    private static byte[] readFile(File file) throws Exception {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) output.write(buffer, 0, read);
            return output.toByteArray();
        }
    }

    private synchronized String saveLatestFrame() {
        FrameStore.Frame frame = frameStore.latest();
        if (frame == null) return null;
        try {
            File directory = timelineDirectory();
            if (!directory.exists() && !directory.mkdirs()) throw new Exception("无法创建照片目录");
            File file = new File(directory, "shot_" + timestamp() + ".jpg");
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(frame.jpeg);
            }
            pruneOldTimelineFiles();
            trimDirectory(directory, 500);
            return file.getName();
        } catch (Exception error) {
            setError("保存照片失败：" + error.getMessage());
            return null;
        }
    }

    @Override
    public String statusJson() {
        try {
            JSONObject json = ok();
            json.put("fps", settings.getFps());
            json.put("quality", settings.getJpegQuality());
            json.put("timelapse", settings.getTimelapseSeconds());
            json.put("torch", settings.isTorchEnabled());
            json.put("recording", recording);
            json.put("recordingAvailable", recordingAvailable);
            json.put("ecoMode", settings.isEcoMode());
            json.put("cameraEnabled", settings.isCameraEnabled());
            json.put("autoLight", settings.isAutoLight());
            json.put("ambientLux", Float.isNaN(ambientLux) ? JSONObject.NULL : ambientLux);
            json.put("ecoCaptureInProgress", ecoCaptureInProgress.get());
            json.put("h264Available", h264Encoder != null);
            json.put("videoWidth", settings.getVideoWidth());
            json.put("videoHeight", settings.getVideoHeight());
            json.put("videoFps", settings.getVideoFps());
            json.put("videoBitrateKbps", settings.getVideoBitrateKbps());
            json.put("publicLowDataMode", settings.isPublicLowDataMode());
            json.put("h264Viewers", h264Store.activeSessions());
            json.put("h264DroppedPackets", h264Store.droppedPackets());
            json.put("lastError", LAST_ERROR);
            Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int level = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            int temperature = battery == null ? Integer.MIN_VALUE : battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            int batteryStatus = battery == null ? BatteryManager.BATTERY_STATUS_UNKNOWN : battery.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
            json.put("batteryPercent", level >= 0 && scale > 0 && level <= scale ? Math.round(level * 100.0 / scale) : JSONObject.NULL);
            json.put("batteryTemperatureC", temperature == Integer.MIN_VALUE ? JSONObject.NULL : temperature / 10.0);
            json.put("batteryCharging", batteryStatus == BatteryManager.BATTERY_STATUS_UNKNOWN ? JSONObject.NULL : batteryStatus == BatteryManager.BATTERY_STATUS_CHARGING);
            json.put("batteryFull", batteryStatus == BatteryManager.BATTERY_STATUS_UNKNOWN ? JSONObject.NULL : batteryStatus == BatteryManager.BATTERY_STATUS_FULL);
            JSONArray addresses = new JSONArray();
            for (NetworkUtils.Address address : NetworkUtils.ipv4Addresses()) {
                JSONObject item = new JSONObject();
                item.put("label", address.label);
                item.put("host", address.host);
                addresses.put(item);
            }
            json.put("addresses", addresses);
            return json.toString();
        } catch (Exception error) {
            return failure(error.getMessage());
        }
    }

    @Override
    public synchronized String updateSettings(Map<String, String> parameters) {
        try {
            Integer fps = integer(parameters.get("fps"));
            Integer quality = integer(parameters.get("quality"));
            Integer timelapse = integer(parameters.get("timelapse"));
            Boolean torch = bool(parameters.get("torch"));
            Boolean eco = bool(parameters.get("eco"));
            Boolean cameraEnabled = bool(parameters.get("cameraEnabled"));
            Boolean autoLight = bool(parameters.get("autoLight"));
            Integer videoHeight = integer(parameters.get("videoHeight"));
            Integer videoFps = integer(parameters.get("videoFps"));
            Integer videoBitrate = integer(parameters.get("videoBitrateKbps"));
            Boolean publicLowData = bool(parameters.get("publicLowData"));
            if (Boolean.TRUE.equals(eco) && (recording || recordingStarting)) {
                return failure("请先停止录像，再开启省电模式");
            }
            if (Boolean.FALSE.equals(cameraEnabled) && (recording || recordingStarting)) {
                Log.w(LOG_TAG, "Camera disable rejected while recording");
                return failure("请先停止录像，再关闭摄像头");
            }
            boolean modeChanged = (eco != null && eco != settings.isEcoMode())
                    || (cameraEnabled != null && cameraEnabled != settings.isCameraEnabled());
            boolean videoChanged = videoHeight != null || videoFps != null
                    || videoBitrate != null || publicLowData != null;
            if (videoChanged && (recording || recordingStarting)) {
                return failure("请先停止录像，再修改H.264分辨率、帧率或码率");
            }
            settings.update(fps, quality, timelapse, torch, eco, autoLight);
            if (cameraEnabled != null) {
                settings.setCameraEnabled(cameraEnabled);
                if (modeChanged) Log.i(LOG_TAG, "Remote camera setting changed; enabled=" + cameraEnabled);
                if (!cameraEnabled) frameStore.clear();
            }
            settings.updateVideo(videoHeight, videoFps, videoBitrate, publicLowData);
            if (modeChanged) mainHandler.post(this::applyCameraMode);
            else if (videoChanged && !settings.isEcoMode() && settings.isCameraEnabled()) mainHandler.post(() -> bindCamera(true));
            else if (torch != null && !settings.isEcoMode()) applyTorch(torch);
            return statusJson();
        } catch (Exception error) {
            return failure("参数错误：" + error.getMessage());
        }
    }

    @Override
    public void requestH264KeyFrame() {
        H264Encoder current = h264Encoder;
        if (current != null) current.requestKeyFrame();
    }

    @Override
    public String captureNow() {
        if (!settings.isCameraEnabled()) return failure("摄像头已关闭，请先开启");
        if (settings.isEcoMode()) {
            requestEcoCapture();
            return "{\"ok\":true,\"message\":\"已安排一次省电拍照\"}";
        }
        if (frameStore.latest() == null) return failure("尚无可保存的画面");
        requestLivePhotoCapture();
        return "{\"ok\":true,\"message\":\"正在根据环境光拍照\"}";
    }

    @Override
    public String refocus() {
        if (!settings.isCameraEnabled()) return failure("摄像头已关闭，请先开启");
        if (settings.isEcoMode()) return failure("省电模式下摄像头处于关闭状态");
        if (camera == null) return failure("摄像头尚未就绪");
        try {
            SurfaceOrientedMeteringPointFactory factory =
                    new SurfaceOrientedMeteringPointFactory(1f, 1f);
            MeteringPoint center = factory.createPoint(0.5f, 0.5f);
            FocusMeteringAction action = new FocusMeteringAction.Builder(center,
                    FocusMeteringAction.FLAG_AF | FocusMeteringAction.FLAG_AE)
                    .setAutoCancelDuration(5, TimeUnit.SECONDS)
                    .build();
            camera.getCameraControl().startFocusAndMetering(action);
            return "{\"ok\":true,\"message\":\"已触发中心对焦\"}";
        } catch (Exception error) {
            return failure("对焦失败：" + error.getMessage());
        }
    }

    private void applyTorch(boolean enabled) {
        if (camera == null) return;
        if (!camera.getCameraInfo().hasFlashUnit()) {
            settings.update(null, null, null, false, null, null);
            return;
        }
        camera.getCameraControl().enableTorch(enabled);
    }

    private boolean shouldUseSupplementalLight() {
        if (!settings.isAutoLight()) return false;
        if (!Float.isNaN(ambientLux)) return ambientLux < 35f;
        FrameStore.Frame frame = frameStore.latest();
        if (frame == null) return false;
        Bitmap bitmap = null;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 8;
            bitmap = BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.length, options);
            if (bitmap == null) return false;
            long total = 0;
            int samples = 0;
            int stepX = Math.max(1, bitmap.getWidth() / 16);
            int stepY = Math.max(1, bitmap.getHeight() / 12);
            for (int y = 0; y < bitmap.getHeight(); y += stepY) {
                for (int x = 0; x < bitmap.getWidth(); x += stepX) {
                    int color = bitmap.getPixel(x, y);
                    int red = (color >> 16) & 0xff;
                    int green = (color >> 8) & 0xff;
                    int blue = color & 0xff;
                    total += (red * 299L + green * 587L + blue * 114L) / 1000L;
                    samples++;
                }
            }
            return samples > 0 && total / samples < 68;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() == Sensor.TYPE_LIGHT && event.values.length > 0) {
            ambientLux = event.values[0];
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        // No action required. The latest lux reading is sufficient for threshold decisions.
    }

    @Override
    public synchronized String setRecording(boolean enabled) {
        if (enabled) {
            if (!settings.isCameraEnabled()) return failure("摄像头已关闭，请先开启");
            if (settings.isEcoMode()) return failure("省电模式下不能录像");
            if (!recordingAvailable || videoCapture == null) return failure("此设备不支持边直播边录像");
            if (recording || recordingStarting) return "{\"ok\":true,\"message\":\"录像已在进行\"}";
            recordingStarting = true;
            String sessionId = "manual-" + UUID.randomUUID();
            activeSessionId = sessionId;
            mainHandler.post(() -> startRecordingOnMain(recordingsDirectory(), "record_",
                    null, 0, sessionId));
            return "{\"ok\":true,\"message\":\"正在开始录像\"}";
        }
        mainHandler.post(() -> {
            Recording current;
            synchronized (CameraStreamService.this) {
                current = activeRecording;
            }
            if (current != null) current.stop();
        });
        return "{\"ok\":true,\"message\":\"正在停止录像\"}";
    }

    @Override
    public synchronized String startClip(Map<String, String> parameters) {
        if (!settings.isCameraEnabled()) return failure("摄像头已关闭，请先开启");
        if (recording || recordingStarting) return failure("已有录像任务正在进行");
        int seconds = 5;
        try {
            Integer requested = integer(parameters.get("seconds"));
            if (requested != null) seconds = StreamSettings.clamp(requested, 1, 30);
        } catch (Exception error) {
            return failure("短片时长无效");
        }
        ClipJob job = new ClipJob(UUID.randomUUID().toString(), seconds);
        lastClipJob = job;
        recordingStarting = true;
        activeSessionId = job.id;
        int duration = seconds;
        boolean restoreEco = settings.isEcoMode();
        mainHandler.post(() -> startClipPipeline(job, duration, restoreEco));
        return job.toJson();
    }

    private void startClipPipeline(ClipJob job, int duration, boolean restoreEco) {
        if (restoreEco) {
            cameraModeGeneration.incrementAndGet();
            setHighPerformanceWifi(true);
            try {
                bindCamera(true);
            } catch (Exception error) {
                failClipStartup(job, "临时启动摄像头失败：" + error.getMessage(), true);
                return;
            }
        }
        if (!recordingAvailable || videoCapture == null || camera == null) {
            failClipStartup(job, "此设备不支持录像", restoreEco);
            return;
        }
        prepareRecordingWithAutoLight(clipsDirectory(), "clip_", job,
                duration, job.id, restoreEco);
    }

    private void failClipStartup(ClipJob job, String message, boolean restoreEco) {
        recordingStarting = false;
        activeSessionId = "";
        job.status = "error";
        job.error = message;
        setError(message);
        if (restoreEco) restoreEcoAfterRecording();
    }

    @Override
    public String clipStatus(Map<String, String> parameters) {
        ClipJob job = lastClipJob;
        String requestedId = parameters.get("id");
        if (job == null || requestedId == null || !job.id.equals(requestedId)) {
            return failure("未找到短片任务");
        }
        return job.toJson();
    }

    private void startRecordingOnMain(File directory, String prefix, ClipJob clipJob,
                                      int autoStopSeconds, String sessionId) {
        prepareRecordingWithAutoLight(directory, prefix, clipJob,
                autoStopSeconds, sessionId, false);
    }

    private void prepareRecordingWithAutoLight(File directory, String prefix, ClipJob clipJob,
                                               int autoStopSeconds, String sessionId,
                                               boolean restoreEco) {
        boolean temporaryTorch = settings.isAutoLight() && !settings.isTorchEnabled()
                && shouldUseSupplementalLight() && camera != null
                && camera.getCameraInfo().hasFlashUnit();
        if (temporaryTorch) {
            autoTorchSessionId = sessionId;
            camera.getCameraControl().enableTorch(true);
            mainHandler.postDelayed(() -> beginRecording(directory, prefix, clipJob,
                    autoStopSeconds, sessionId, restoreEco), 400);
        } else {
            beginRecording(directory, prefix, clipJob, autoStopSeconds, sessionId, restoreEco);
        }
    }

    private void beginRecording(File directory, String prefix, ClipJob clipJob,
                                int autoStopSeconds, String sessionId,
                                boolean restoreEco) {
        try {
            if (!directory.exists() && !directory.mkdirs()) throw new Exception("无法创建录像目录");
            File file = new File(directory, prefix + timestamp() + ".mp4");
            if (clipJob != null) clipJob.name = file.getName();
            FileOutputOptions options = new FileOutputOptions.Builder(file).build();
            PendingRecording pending = videoCapture.getOutput().prepareRecording(this, options);
            activeRecording = pending.start(ContextCompat.getMainExecutor(this), event -> {
                if (event instanceof VideoRecordEvent.Start) {
                    recording = true;
                    recordingStarting = false;
                    if (clipJob != null) clipJob.status = "recording";
                    if (autoStopSeconds > 0) {
                        scheduler.schedule(() -> mainHandler.post(() -> {
                            Recording current;
                            synchronized (CameraStreamService.this) {
                                current = sessionId.equals(activeSessionId) ? activeRecording : null;
                            }
                            if (current != null) current.stop();
                        }), autoStopSeconds, TimeUnit.SECONDS);
                    }
                } else if (event instanceof VideoRecordEvent.Finalize) {
                    VideoRecordEvent.Finalize finalizeEvent = (VideoRecordEvent.Finalize) event;
                    if (finalizeEvent.hasError()) {
                        String message = "录像结束：" + finalizeEvent.getCause();
                        setError(message);
                        if (clipJob != null) {
                            clipJob.status = "error";
                            clipJob.error = message;
                        }
                    } else if (clipJob != null) {
                        clipJob.status = "ready";
                    }
                    recording = false;
                    recordingStarting = false;
                    synchronized (CameraStreamService.this) {
                        if (activeRecording != null) activeRecording.close();
                        activeRecording = null;
                        activeSessionId = "";
                    }
                    disableAutomaticTorch(sessionId);
                    trimDirectory(directory, clipJob == null ? 30 : 50);
                    if (restoreEco) mainHandler.post(this::restoreEcoAfterRecording);
                }
            });
        } catch (Exception error) {
            recording = false;
            recordingStarting = false;
            activeSessionId = "";
            if (clipJob != null) {
                clipJob.status = "error";
                clipJob.error = "开始录像失败：" + error.getMessage();
            }
            disableAutomaticTorch(sessionId);
            setError("开始录像失败：" + error.getMessage());
            if (restoreEco) restoreEcoAfterRecording();
        }
    }

    private void disableAutomaticTorch(String sessionId) {
        if (!sessionId.equals(autoTorchSessionId)) return;
        autoTorchSessionId = "";
        if (camera != null && !settings.isTorchEnabled()) {
            camera.getCameraControl().enableTorch(false);
        }
    }

    private void restoreEcoAfterRecording() {
        if (!settings.isEcoMode()) return;
        cameraModeGeneration.incrementAndGet();
        if (cameraProvider != null) cameraProvider.unbindAll();
        camera = null;
        imageAnalysis = null;
        videoCapture = null;
        recordingAvailable = false;
        setHighPerformanceWifi(false);
    }

    @Override
    public String timelineJson() {
        pruneOldTimelineFiles();
        return filesJson(timelineDirectory(), ".jpg", 120);
    }

    @Override
    public String recordingsJson() {
        return filesJson(recordingsDirectory(), ".mp4", 30);
    }

    @Override
    public String clipsJson() {
        return filesJson(clipsDirectory(), ".mp4", 50);
    }

    @Override
    public File timelineFile(String name) {
        return childIfValid(timelineDirectory(), name, ".jpg");
    }

    @Override
    public File recordingFile(String name) {
        return childIfValid(recordingsDirectory(), name, ".mp4");
    }

    @Override
    public File clipFile(String name) {
        return childIfValid(clipsDirectory(), name, ".mp4");
    }

    private String filesJson(File directory, String suffix, int limit) {
        try {
            JSONObject json = ok();
            JSONArray items = new JSONArray();
            for (File file : sortedFiles(directory, suffix, limit)) {
                JSONObject item = new JSONObject();
                item.put("name", file.getName());
                item.put("time", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                        .format(new Date(file.lastModified())));
                item.put("bytes", file.length());
                items.put(item);
            }
            json.put("items", items);
            return json.toString();
        } catch (Exception error) {
            return failure(error.getMessage());
        }
    }

    private File timelineDirectory() {
        File root = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        return new File(root == null ? getFilesDir() : root, "PrintCam/timelapse");
    }

    private void pruneOldTimelineFiles() {
        File directory = timelineDirectory();
        File[] files = directory.listFiles(file -> file.isFile() && file.getName().endsWith(".jpg"));
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - TIMELINE_RETENTION_MS;
        for (File file : files) {
            if (file.lastModified() < cutoff) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    private File recordingsDirectory() {
        File root = getExternalFilesDir(Environment.DIRECTORY_MOVIES);
        return new File(root == null ? getFilesDir() : root, "PrintCam/recordings");
    }

    private File clipsDirectory() {
        File root = getExternalFilesDir(Environment.DIRECTORY_MOVIES);
        return new File(root == null ? getFilesDir() : root, "PrintCam/clips");
    }

    private static final class ClipJob {
        final String id;
        final int seconds;
        final long createdAt = System.currentTimeMillis();
        volatile String status = "queued";
        volatile String name = "";
        volatile String error = "";

        ClipJob(String id, int seconds) {
            this.id = id;
            this.seconds = seconds;
        }

        String toJson() {
            try {
                JSONObject json = ok();
                json.put("id", id);
                json.put("seconds", seconds);
                json.put("status", status);
                json.put("name", name);
                json.put("error", error);
                json.put("elapsed", Math.min(seconds,
                        Math.max(0, (System.currentTimeMillis() - createdAt) / 1000L)));
                return json.toString();
            } catch (Exception exception) {
                return failure(exception.getMessage());
            }
        }
    }

    private static File childIfValid(File parent, String name, String suffix) {
        if (name == null || name.contains("..") || !name.endsWith(suffix)) return null;
        File candidate = new File(parent, name);
        try {
            if (!candidate.getCanonicalPath().startsWith(parent.getCanonicalPath() + File.separator)) return null;
        } catch (Exception error) {
            return null;
        }
        return candidate;
    }

    private static List<File> sortedFiles(File directory, String suffix, int limit) {
        File[] files = directory.listFiles(file -> file.isFile() && file.getName().endsWith(suffix));
        if (files == null) return new ArrayList<>();
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        return new ArrayList<>(Arrays.asList(files).subList(0, Math.min(limit, files.length)));
    }

    private static void trimDirectory(File directory, int keep) {
        File[] files = directory.listFiles(File::isFile);
        if (files == null || files.length <= keep) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        for (int index = keep; index < files.length; index++) {
            //noinspection ResultOfMethodCallIgnored
            files[index].delete();
        }
    }

    private static Integer integer(String value) {
        return value == null || value.isEmpty() ? null : Integer.parseInt(value);
    }

    private static Boolean bool(String value) {
        return value == null || value.isEmpty() ? null : Boolean.parseBoolean(value);
    }

    private static JSONObject ok() throws Exception {
        JSONObject json = new JSONObject();
        json.put("ok", true);
        return json;
    }

    private static String failure(String message) {
        try {
            JSONObject json = new JSONObject();
            json.put("ok", false);
            json.put("error", message == null ? "未知错误" : message);
            return json.toString();
        } catch (Exception ignored) {
            return "{\"ok\":false}";
        }
    }

    private static String timestamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
    }

    private static void setError(String message) {
        if (message != null && !message.equals(LAST_ERROR)) {
            int separator = message.indexOf('：');
            Log.w(LOG_TAG, "Camera event: " + (separator > 0 ? message.substring(0, separator) : "operation failed or degraded"));
        }
        LAST_ERROR = message == null ? "" : message;
    }

    public static String getToken(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String existing = preferences.getString("token", null);
        if (existing != null && existing.length() >= 24) return existing;
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        preferences.edit().putString("token", token).apply();
        return token;
    }

    @Override
    public void onDestroy() {
        Log.i(LOG_TAG, "Camera service stopping");
        RUNNING = false;
        if (sensorManager != null) sensorManager.unregisterListener(this);
        if (activeRecording != null) {
            try { activeRecording.stop(); } catch (Exception ignored) {}
        }
        if (server != null) server.stop();
        if (cameraProvider != null) cameraProvider.unbindAll();
        stopH264Encoder();
        cameraExecutor.shutdownNow();
        scheduler.shutdownNow();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
