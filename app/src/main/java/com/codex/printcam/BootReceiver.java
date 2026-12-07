package com.codex.printcam;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

import androidx.core.content.ContextCompat;

public class BootReceiver extends BroadcastReceiver {
    static final String ACTION_RESTART = "com.codex.printcam.RESTART_CAMERA_SERVICE";

    @Override public void onReceive(Context context, Intent intent) {
        if (!LongRunSettings.isEnabled(context)) return;
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) return;
        try {
            ContextCompat.startForegroundService(context,
                    new Intent(context, CameraStreamService.class));
        } catch (Exception ignored) {
            // 部分新系统禁止在开机广播中直接启动摄像头前台服务；
            // 用户解锁并打开应用后会再次启动。
        }
    }
}
