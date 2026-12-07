package com.codex.printcam;

import android.content.Context;
import android.content.SharedPreferences;

public final class StreamSettings {
    private static final String PREFS = "stream_settings";
    private final SharedPreferences preferences;

    private volatile int fps;
    private volatile int jpegQuality;
    private volatile int timelapseSeconds;
    private volatile boolean torchEnabled;
    private volatile boolean ecoMode;
    private volatile boolean cameraEnabled;
    private volatile boolean autoLight;
    private volatile int videoHeight;
    private volatile int videoFps;
    private volatile int videoBitrateKbps;
    private volatile boolean publicLowDataMode;

    public StreamSettings(Context context) {
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        fps = clamp(preferences.getInt("fps", 10), 1, 20);
        jpegQuality = clamp(preferences.getInt("quality", 72), 30, 95);
        timelapseSeconds = clamp(preferences.getInt("timelapse", 0), 0, 86400);
        torchEnabled = preferences.getBoolean("torch", false);
        ecoMode = preferences.getBoolean("eco", false);
        cameraEnabled = preferences.getBoolean("camera_enabled", true);
        autoLight = preferences.getBoolean("auto_light", true);
        publicLowDataMode = preferences.getBoolean("public_low_data", false);
        if (publicLowDataMode) {
            videoHeight = normalizePublicHeight(preferences.getInt("video_height", 360));
            videoFps = clamp(preferences.getInt("video_fps", 8), 8, 10);
            videoBitrateKbps = clamp(preferences.getInt("video_bitrate_kbps", 600), 500, 800);
        } else {
            videoHeight = normalizeVideoHeight(preferences.getInt("video_height", 720));
            videoFps = clamp(preferences.getInt("video_fps", 15), 5, 20);
            videoBitrateKbps = clamp(preferences.getInt("video_bitrate_kbps", 1600), 300, 4000);
        }
        if (ecoMode && timelapseSeconds == 0) timelapseSeconds = 60;
    }

    public int getFps() { return fps; }
    public int getJpegQuality() { return jpegQuality; }
    public int getTimelapseSeconds() { return timelapseSeconds; }
    public boolean isTorchEnabled() { return torchEnabled; }
    public boolean isEcoMode() { return ecoMode; }
    public boolean isCameraEnabled() { return cameraEnabled; }
    public synchronized void setCameraEnabled(boolean enabled) {
        cameraEnabled = enabled;
        preferences.edit().putBoolean("camera_enabled", enabled).apply();
    }
    public boolean isAutoLight() { return autoLight; }
    public int getVideoHeight() { return videoHeight; }
    public int getVideoWidth() {
        if (videoHeight <= 360) return 640;
        if (videoHeight <= 480) return 854;
        return 1280;
    }
    public int getVideoFps() { return videoFps; }
    public int getVideoBitrateKbps() { return videoBitrateKbps; }
    public boolean isPublicLowDataMode() { return publicLowDataMode; }

    public synchronized void update(Integer newFps, Integer newQuality,
                                    Integer newTimelapseSeconds, Boolean newTorch,
                                    Boolean newEcoMode, Boolean newAutoLight) {
        if (newFps != null) fps = clamp(newFps, 1, 20);
        if (newQuality != null) jpegQuality = clamp(newQuality, 30, 95);
        if (newTimelapseSeconds != null) timelapseSeconds = clamp(newTimelapseSeconds, 0, 86400);
        if (newTorch != null) torchEnabled = newTorch;
        if (newEcoMode != null) ecoMode = newEcoMode;
        if (newAutoLight != null) autoLight = newAutoLight;
        if (ecoMode && timelapseSeconds == 0) timelapseSeconds = 60;
        if (ecoMode) torchEnabled = false;
        preferences.edit()
                .putInt("fps", fps)
                .putInt("quality", jpegQuality)
                .putInt("timelapse", timelapseSeconds)
                .putBoolean("torch", torchEnabled)
                .putBoolean("eco", ecoMode)
                .putBoolean("auto_light", autoLight)
                .apply();
    }

    public synchronized void updateVideo(Integer newHeight, Integer newFps,
                                         Integer newBitrateKbps, Boolean newPublicLowDataMode) {
        boolean enablingPublicMode = Boolean.TRUE.equals(newPublicLowDataMode) && !publicLowDataMode;
        if (newPublicLowDataMode != null) publicLowDataMode = newPublicLowDataMode;
        if (publicLowDataMode) {
            if (newHeight != null) {
                videoHeight = normalizePublicHeight(newHeight);
            } else if (enablingPublicMode) {
                videoHeight = 360;
            }
            if (newFps != null) {
                videoFps = clamp(newFps, 8, 10);
            } else if (enablingPublicMode) {
                videoFps = 8;
            }
            if (newBitrateKbps != null) {
                videoBitrateKbps = clamp(newBitrateKbps, 500, 800);
            } else if (enablingPublicMode) {
                videoBitrateKbps = 600;
            }
        } else {
            if (newHeight != null) videoHeight = normalizeVideoHeight(newHeight);
            if (newFps != null) videoFps = clamp(newFps, 5, 20);
            if (newBitrateKbps != null) videoBitrateKbps = clamp(newBitrateKbps, 300, 4000);
        }
        preferences.edit()
                .putInt("video_height", videoHeight)
                .putInt("video_fps", videoFps)
                .putInt("video_bitrate_kbps", videoBitrateKbps)
                .putBoolean("public_low_data", publicLowDataMode)
                .apply();
    }

    private static int normalizeVideoHeight(int value) {
        if (value <= 420) return 360;
        if (value <= 600) return 480;
        return 720;
    }

    private static int normalizePublicHeight(int value) {
        return value <= 420 ? 360 : 480;
    }

    static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
