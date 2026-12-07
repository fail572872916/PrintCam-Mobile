package com.codex.printcam;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

final class H264Encoder {
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private final H264StreamStore store;
    private final int width;
    private final int height;
    private final int fps;
    private final int bitrateKbps;
    private final ExecutorService outputExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean running = new AtomicBoolean();
    private MediaCodec codec;
    private Surface inputSurface;

    H264Encoder(H264StreamStore store, int width, int height, int fps, int bitrateKbps) {
        this.store = store;
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.bitrateKbps = bitrateKbps;
        store.setVideoFormat(width, height);
    }

    Surface start() throws IOException {
        try {
            return startCodec(fps, Build.VERSION.SDK_INT >= Build.VERSION_CODES.R);
        } catch (Exception lowLatencyFailure) {
            releaseCodec();
            return startCodec(fps, false);
        }
    }

    private Surface startCodec(int fps, boolean lowLatency) throws IOException {
        MediaFormat format = MediaFormat.createVideoFormat(MIME,
                width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrateKbps * 1000);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, Math.max(8, Math.min(20, fps)));
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            format.setInteger(MediaFormat.KEY_PRIORITY, 0);
        }
        if (lowLatency && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        }
        codec = MediaCodec.createEncoderByType(MIME);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        inputSurface = codec.createInputSurface();
        codec.start();
        running.set(true);
        outputExecutor.execute(this::drainOutput);
        return inputSurface;
    }

    void requestKeyFrame() {
        MediaCodec current = codec;
        if (current == null || !running.get()) return;
        try {
            Bundle parameters = new Bundle();
            parameters.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            current.setParameters(parameters);
        } catch (Exception ignored) {
        }
    }

    private void drainOutput() {
        MediaCodec current = codec;
        if (current == null) return;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (running.get()) {
            try {
                int index = current.dequeueOutputBuffer(info, 10_000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat output = current.getOutputFormat();
                    store.publishCodecConfig(copy(output.getByteBuffer("csd-0")),
                            copy(output.getByteBuffer("csd-1")));
                } else if (index >= 0) {
                    ByteBuffer buffer = current.getOutputBuffer(index);
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        byte[] bytes = new byte[info.size];
                        buffer.get(bytes);
                        store.publish(bytes, info.flags, info.presentationTimeUs);
                    }
                    current.releaseOutputBuffer(index, false);
                }
            } catch (Exception error) {
                if (running.get()) CameraStreamService.LAST_ERROR =
                        "H.264编码失败：" + error.getMessage();
                break;
            }
        }
    }

    private static byte[] copy(ByteBuffer source) {
        if (source == null) return null;
        ByteBuffer duplicate = source.duplicate();
        byte[] bytes = new byte[duplicate.remaining()];
        duplicate.get(bytes);
        return bytes;
    }

    void stop() {
        if (!running.getAndSet(false)) return;
        releaseCodec();
        outputExecutor.shutdownNow();
    }

    private void releaseCodec() {
        running.set(false);
        try { if (codec != null) codec.signalEndOfInputStream(); } catch (Exception ignored) {}
        try { if (codec != null) codec.stop(); } catch (Exception ignored) {}
        try { if (codec != null) codec.release(); } catch (Exception ignored) {}
        try { if (inputSurface != null) inputSurface.release(); } catch (Exception ignored) {}
        codec = null;
        inputSurface = null;
    }
}
