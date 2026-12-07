package com.codex.printcam;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.YuvImage;

import androidx.camera.core.ImageProxy;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

final class JpegConverter {
    private JpegConverter() {}

    static byte[] toJpeg(ImageProxy image, int quality) {
        byte[] nv21 = yuv420ToNv21(image);
        YuvImage yuv = new YuvImage(nv21, ImageFormat.NV21, image.getWidth(), image.getHeight(), null);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!yuv.compressToJpeg(new Rect(0, 0, image.getWidth(), image.getHeight()), quality, output)) {
            return null;
        }
        byte[] jpeg = output.toByteArray();
        int rotation = image.getImageInfo().getRotationDegrees();
        return rotation == 0 ? jpeg : rotate(jpeg, rotation, quality);
    }

    private static byte[] yuv420ToNv21(ImageProxy image) {
        int width = image.getWidth();
        int height = image.getHeight();
        byte[] output = new byte[width * height * 3 / 2];
        ImageProxy.PlaneProxy[] planes = image.getPlanes();
        copyPlane(planes[0], width, height, output, 0, 1);
        int chromaOffset = width * height;
        copyPlane(planes[2], width / 2, height / 2, output, chromaOffset, 2);
        copyPlane(planes[1], width / 2, height / 2, output, chromaOffset + 1, 2);
        return output;
    }

    private static void copyPlane(ImageProxy.PlaneProxy plane, int width, int height,
                                  byte[] output, int offset, int outputPixelStride) {
        ByteBuffer buffer = plane.getBuffer().duplicate();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        byte[] row = new byte[rowStride];
        for (int rowIndex = 0; rowIndex < height; rowIndex++) {
            int length = Math.min(rowStride, buffer.remaining());
            buffer.get(row, 0, length);
            for (int column = 0; column < width; column++) {
                int source = column * pixelStride;
                if (source < length && offset < output.length) {
                    output[offset] = row[source];
                }
                offset += outputPixelStride;
            }
            int nextRowPosition = Math.min(buffer.limit(), (rowIndex + 1) * rowStride);
            buffer.position(nextRowPosition);
        }
    }

    private static byte[] rotate(byte[] jpeg, int degrees, int quality) {
        Bitmap source = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (source == null) return jpeg;
        Matrix matrix = new Matrix();
        matrix.postRotate(degrees);
        Bitmap rotated = Bitmap.createBitmap(source, 0, 0,
                source.getWidth(), source.getHeight(), matrix, true);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        rotated.compress(Bitmap.CompressFormat.JPEG, quality, output);
        if (rotated != source) rotated.recycle();
        source.recycle();
        return output.toByteArray();
    }
}
