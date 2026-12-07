package com.codex.printcam;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONArray;

public class MainActivity extends AppCompatActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // 观看专用手机直接进监控画面；本机摄像头服务运行中则留在选择页，方便管理摄像头
        if (hasSavedViewerDevices() && !CameraStreamService.RUNNING) {
            startActivity(new Intent(this, ViewerActivity.class));
            return;
        }

        findViewById(R.id.cameraModeButton).setOnClickListener(v ->
                startActivity(new Intent(this, CameraActivity.class)));
        findViewById(R.id.viewerModeButton).setOnClickListener(v ->
                startActivity(new Intent(this, ViewerActivity.class)));
    }

    private boolean hasSavedViewerDevices() {
        try {
            SharedPreferences preferences = getSharedPreferences("viewer_bookmarks", MODE_PRIVATE);
            return new JSONArray(preferences.getString("items", "[]")).length() > 0;
        } catch (Exception error) {
            return false;
        }
    }
}




