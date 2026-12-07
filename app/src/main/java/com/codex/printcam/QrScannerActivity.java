package com.codex.printcam;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Size;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class QrScannerActivity extends AppCompatActivity {
    public static final String RESULT_URL = "connectionUrl";
    private final ExecutorService analyzerExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean finished = new AtomicBoolean();
    private PreviewView previewView;
    private ProcessCameraProvider cameraProvider;

    private final ActivityResultLauncher<String> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) startCamera();
                else {
                    Toast.makeText(this, "扫码需要摄像头权限", Toast.LENGTH_LONG).show();
                    finish();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_qr_scanner);
        previewView = findViewById(R.id.qrPreview);
        findViewById(R.id.cancelScanButton).setOnClickListener(v -> finish());
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) startCamera();
        else permissionLauncher.launch(Manifest.permission.CAMERA);
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                cameraProvider = future.get();
                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());
                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setTargetResolution(new Size(1280, 720))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();
                analysis.setAnalyzer(analyzerExecutor, image -> {
                    try {
                        Result result = decode(image.getPlanes()[0].getBuffer(),
                                image.getPlanes()[0].getRowStride(), image.getWidth(), image.getHeight());
                        if (result != null && valid(result.getText()) && finished.compareAndSet(false, true)) {
                            runOnUiThread(() -> {
                                Intent data = new Intent();
                                data.putExtra(RESULT_URL, result.getText());
                                setResult(RESULT_OK, data);
                                finish();
                            });
                        }
                    } catch (Exception ignored) {
                    } finally {
                        image.close();
                    }
                });
                cameraProvider.unbindAll();
                cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA,
                        preview, analysis);
            } catch (Exception error) {
                Toast.makeText(this, "无法启动扫码：" + error.getMessage(), Toast.LENGTH_LONG).show();
                finish();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private static Result decode(ByteBuffer sourceBuffer, int rowStride, int width, int height) {
        ByteBuffer buffer = sourceBuffer.duplicate();
        byte[] compact = new byte[width * height];
        byte[] row = new byte[rowStride];
        for (int y = 0; y < height; y++) {
            int count = Math.min(rowStride, buffer.remaining());
            buffer.get(row, 0, count);
            System.arraycopy(row, 0, compact, y * width, Math.min(width, count));
            int next = Math.min(buffer.limit(), (y + 1) * rowStride);
            buffer.position(next);
        }
        PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(compact,
                width, height, 0, 0, width, height, false);
        BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        try {
            return new MultiFormatReader().decode(bitmap, hints);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean valid(String value) {
        if (value == null) return false;
        String lower = value.toLowerCase();
        return (lower.startsWith("http://") || lower.startsWith("https://"))
                && lower.contains("token=");
    }

    @Override
    protected void onDestroy() {
        if (cameraProvider != null) cameraProvider.unbindAll();
        analyzerExecutor.shutdownNow();
        super.onDestroy();
    }
}
