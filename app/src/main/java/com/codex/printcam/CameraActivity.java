package com.codex.printcam;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.switchmaterial.SwitchMaterial;

import java.util.ArrayList;
import java.util.List;

public class CameraActivity extends AppCompatActivity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status;
    private TextView addresses;
    private TextView qrLabel;
    private ImageView qrImage;
    private List<NetworkUtils.Address> qrAddresses = new ArrayList<>();
    private int qrIndex;
    private String renderedQrUrl = "";

    private final Runnable refreshTask = new Runnable() {
        @Override public void run() {
            refresh();
            handler.postDelayed(this, 2000);
        }
    };

    private final ActivityResultLauncher<String[]> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                        == PackageManager.PERMISSION_GRANTED) startServiceNow();
                else Toast.makeText(this, "需要摄像头权限", Toast.LENGTH_LONG).show();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_camera);
        status = findViewById(R.id.serviceStatus);
        addresses = findViewById(R.id.addressText);
        qrLabel = findViewById(R.id.qrLabel);
        qrImage = findViewById(R.id.qrImage);

        SwitchMaterial longRunSwitch = findViewById(R.id.longRunSwitch);
        longRunSwitch.setChecked(LongRunSettings.isEnabled(this));
        longRunSwitch.setOnCheckedChangeListener((button, enabled) -> {
            LongRunSettings.setEnabled(this, enabled);
            if (enabled) {
                ensurePermissionsAndStart();
                Toast.makeText(this, "长期运行模式已开启", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "长期运行模式已关闭", Toast.LENGTH_SHORT).show();
            }
        });
        findViewById(R.id.batterySettingsButton).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception error) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        });

        findViewById(R.id.startServiceButton).setOnClickListener(v -> ensurePermissionsAndStart());
        findViewById(R.id.stopServiceButton).setOnClickListener(v -> {
            stopService(new Intent(this, CameraStreamService.class));
            Toast.makeText(this, "正在停止服务", Toast.LENGTH_SHORT).show();
        });
        findViewById(R.id.copyLinkButton).setOnClickListener(v -> copyPreferredLink("/", "PrintCam连接链接"));
        findViewById(R.id.copyWatchLinkButton).setOnClickListener(v -> {
            if (CameraStreamService.RUNNING) copyPreferredLink("/watch", "PrintCam网页观看链接");
            else Toast.makeText(this, "请先启动摄像头服务", Toast.LENGTH_SHORT).show();
        });
        findViewById(R.id.switchQrButton).setOnClickListener(v -> {
            if (!qrAddresses.isEmpty()) {
                qrIndex = (qrIndex + 1) % qrAddresses.size();
                renderedQrUrl = "";
                renderQr();
            }
        });
        findViewById(R.id.openLocalButton).setOnClickListener(v -> {
            Intent intent = new Intent(this, ViewerActivity.class);
            intent.putExtra("connectionUrl", completeUrl("127.0.0.1"));
            intent.putExtra("name", "本机摄像头");
            startActivity(intent);
        });
    }

    private void ensurePermissionsAndStart() {
        List<String> requests = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) requests.add(Manifest.permission.CAMERA);
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requests.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (requests.isEmpty()) startServiceNow();
        else permissionLauncher.launch(requests.toArray(new String[0]));
    }

    private void startServiceNow() {
        ContextCompat.startForegroundService(this, new Intent(this, CameraStreamService.class));
        Toast.makeText(this, "摄像头服务已启动", Toast.LENGTH_SHORT).show();
    }

    private void refresh() {
        boolean running = CameraStreamService.RUNNING;
        status.setText(running
                ? "服务运行中 · HTTP端口 " + CameraStreamService.PORT
                    + (LongRunSettings.isEnabled(this) ? " · 长期运行" : "")
                    + (CameraStreamService.LAST_ERROR.isEmpty() ? "" : "\n提示：" + CameraStreamService.LAST_ERROR)
                : "服务未启动");
        List<NetworkUtils.Address> latest = NetworkUtils.ipv4Addresses();
        latest.sort((a, b) -> Boolean.compare(NetworkUtils.isWifiLanAddress(this, b.host),
                NetworkUtils.isWifiLanAddress(this, a.host)));
        StringBuilder builder = new StringBuilder();
        for (NetworkUtils.Address address : latest) {
            builder.append(address.label).append("：").append(completeUrl(address.host)).append('\n');
        }
        if (builder.length() == 0) builder.append("尚未发现可用网络地址");
        addresses.setText(builder.toString().trim());
        if (!sameAddresses(qrAddresses, latest)) {
            qrAddresses = latest;
            qrIndex = Math.min(qrIndex, Math.max(0, qrAddresses.size() - 1));
            renderedQrUrl = "";
        }
        renderQr();
    }

    private String completeUrl(String host) {
        return completeUrl(host, "/");
    }

    private String completeUrl(String host, String path) {
        String base = "http://" + host + ':' + CameraStreamService.PORT + path;
        return NetworkUtils.isWifiLanAddress(this, host) ? base : base + "?token=" + CameraStreamService.getToken(this);
    }

    private void copyPreferredLink(String path, String label) {
        if (qrAddresses.isEmpty()) {
            Toast.makeText(this, "尚未发现网络地址", Toast.LENGTH_SHORT).show();
            return;
        }
        NetworkUtils.Address selected = qrAddresses.get(Math.min(qrIndex, qrAddresses.size() - 1));
        String link = completeUrl(selected.host, path);
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = ClipData.newPlainText(label, link);
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        clip.getDescription().setExtras(extras);
        clipboard.setPrimaryClip(clip);
        Toast.makeText(this, "已复制「" + selected.label + "」" + label, Toast.LENGTH_SHORT).show();
    }

    private void renderQr() {
        if (qrAddresses.isEmpty()) {
            qrImage.setImageDrawable(null);
            qrLabel.setText("连接网络后生成二维码");
            return;
        }
        NetworkUtils.Address selected = qrAddresses.get(Math.min(qrIndex, qrAddresses.size() - 1));
        String url = completeUrl(selected.host);
        qrLabel.setText(selected.label + "二维码 · " + selected.host);
        if (url.equals(renderedQrUrl)) return;
        try {
            qrImage.setImageBitmap(QrCodeUtils.create(url, 560));
            renderedQrUrl = url;
        } catch (Exception error) {
            qrLabel.setText("二维码生成失败：" + error.getMessage());
        }
    }

    private static boolean sameAddresses(List<NetworkUtils.Address> first,
                                         List<NetworkUtils.Address> second) {
        if (first.size() != second.size()) return false;
        for (int index = 0; index < first.size(); index++) {
            if (!first.get(index).host.equals(second.get(index).host)
                    || !first.get(index).label.equals(second.get(index).label)) return false;
        }
        return true;
    }

    @Override protected void onStart() {
        super.onStart();
        handler.post(refreshTask);
    }

    @Override protected void onStop() {
        handler.removeCallbacks(refreshTask);
        super.onStop();
    }
}


