package com.codex.printcam;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import fi.iki.elonen.NanoHTTPD;

final class MjpegHttpServer extends NanoHTTPD {
    private static final String LOG_TAG = "PrintCamServer";
    interface Control {
        String statusJson();
        String updateSettings(Map<String, String> parameters);
        String captureNow();
        String refocus();
        String setRecording(boolean enabled);
        String startClip(Map<String, String> parameters);
        String clipStatus(Map<String, String> parameters);
        String timelineJson();
        String recordingsJson();
        String clipsJson();
        void requestH264KeyFrame();
        File timelineFile(String name);
        File recordingFile(String name);
        File clipFile(String name);
    }

    private final FrameStore frameStore;
    private final Context context;
    private final H264StreamStore h264Store;
    private final String accessToken;
    private final String indexHtml;
    private final String watchHtml;
    private final Control control;

    MjpegHttpServer(Context context, int port, FrameStore frameStore, H264StreamStore h264Store,
                    String accessToken, Control control) throws IOException {
        super(port);
        this.context = context.getApplicationContext();
        this.frameStore = frameStore;
        this.h264Store = h264Store;
        this.accessToken = accessToken;
        this.control = control;
        this.indexHtml = readAsset(context, "monitor.html");
        this.watchHtml = readAsset(context, "watch.html");
    }

    @Override
    public Response serve(IHTTPSession session) {
        String uri = session.getUri();
        if ("/health".equals(uri)) {
            return json("{\"ok\":true}");
        }
        String fetchSite = session.getHeaders().get("sec-fetch-site");
        String origin = session.getHeaders().get("origin");
        String host = session.getHeaders().get("host");
        boolean pageNavigation = ("/".equals(uri) || "/watch".equals(uri))
                && Method.GET.equals(session.getMethod())
                && "navigate".equalsIgnoreCase(session.getHeaders().get("sec-fetch-mode"));
        if ((fetchSite != null && !fetchSite.equalsIgnoreCase("same-origin") && !fetchSite.equalsIgnoreCase("none") && !pageNavigation)
                || (origin != null && !("http://" + host).equalsIgnoreCase(origin))) {
            return response(Response.Status.FORBIDDEN, "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"不允许跨站访问\"}");
        }
        if (!authorized(session)) {
            Log.w(LOG_TAG, "Access denied: LAN check or token validation failed");
            return response(Response.Status.UNAUTHORIZED, "application/json; charset=utf-8",
                    "{\"ok\":false,\"error\":\"令牌错误\"}");
        }

        try {
            if ("/".equals(uri)) {
                return response(Response.Status.OK, "text/html; charset=utf-8", indexHtml);
            }
            if ("/watch".equals(uri)) {
                Response page = response(Response.Status.OK, "text/html; charset=utf-8", watchHtml);
                page.addHeader("Cache-Control", "no-store");
                page.addHeader("X-Frame-Options", "DENY");
                return page;
            }
            if ("/stream".equals(uri)) {
                Log.i(LOG_TAG, "MJPEG viewer connected");
                Response stream = newChunkedResponse(Response.Status.OK,
                        "multipart/x-mixed-replace; boundary=frame",
                        new MjpegInputStream(frameStore));
                stream.addHeader("Cache-Control", "no-store, no-cache, must-revalidate");
                stream.addHeader("Pragma", "no-cache");
                return stream;
            }
            if ("/stream.h264".equals(uri)) {
                Log.i(LOG_TAG, "H264 viewer connected");
                control.requestH264KeyFrame();
                Response stream = newChunkedResponse(Response.Status.OK,
                        "application/vnd.printcam.h264", new H264InputStream(h264Store));
                stream.addHeader("Cache-Control", "no-store, no-cache, must-revalidate");
                stream.addHeader("Pragma", "no-cache");
                return stream;
            }
            if ("/snapshot.jpg".equals(uri)) {
                FrameStore.Frame frame = frameStore.latest();
                if (frame == null) return jsonError("摄像头尚未产生画面");
                Response image = newFixedLengthResponse(Response.Status.OK, "image/jpeg",
                        new ByteArrayInputStream(frame.jpeg), frame.jpeg.length);
                image.addHeader("Cache-Control", "no-store");
                return image;
            }
            if ("/api/status".equals(uri)) {
                JSONObject status = new JSONObject(control.statusJson());
                status.put("jpegFrameAgeMs", frameStore.latestAgeMs());
                Response result = json(status.toString());
                result.addHeader("Cache-Control", "no-store");
                return result;
            }
            if ("/api/settings".equals(uri)) return json(control.updateSettings(session.getParms()));
            if ("/api/capture".equals(uri)) return json(control.captureNow());
            if ("/api/focus".equals(uri)) return json(control.refocus());
            if ("/api/record/start".equals(uri)) return json(control.setRecording(true));
            if ("/api/record/stop".equals(uri)) return json(control.setRecording(false));
            if ("/api/clip/start".equals(uri)) return json(control.startClip(session.getParms()));
            if ("/api/clip/status".equals(uri)) return json(control.clipStatus(session.getParms()));
            if ("/api/timeline".equals(uri)) return json(control.timelineJson());
            if ("/api/recordings".equals(uri)) return json(control.recordingsJson());
            if ("/api/clips".equals(uri)) return json(control.clipsJson());
            if (uri.startsWith("/media/timelapse/")) {
                return serveFile(control.timelineFile(safeName(uri.substring("/media/timelapse/".length()))),
                        "image/jpeg", false);
            }
            if (uri.startsWith("/media/recordings/")) {
                return serveFile(control.recordingFile(safeName(uri.substring("/media/recordings/".length()))),
                        "video/mp4", true);
            }
            if (uri.startsWith("/media/clips/")) {
                return serveFile(control.clipFile(safeName(uri.substring("/media/clips/".length()))),
                        "video/mp4", true);
            }
        } catch (Exception error) {
            return jsonError(error.getMessage() == null ? "服务器内部错误" : error.getMessage());
        }
        return response(Response.Status.NOT_FOUND, "application/json; charset=utf-8",
                "{\"ok\":false,\"error\":\"未找到接口\"}");
    }

    private boolean authorized(IHTTPSession session) {
        String token = session.getParms().get("token");
        if (accessToken.equals(token)) return true;
        String authorization = session.getHeaders().get("authorization");
        if (authorization != null && authorization.equals("Bearer " + accessToken)) return true;
        String host = session.getHeaders().get("host");
        return host != null && NetworkUtils.isDirectWifiLan(context, session.getRemoteIpAddress(), host);
    }

    private Response serveFile(File file, String mime, boolean attachment) throws IOException {
        if (file == null || !file.isFile()) return jsonError("文件不存在");
        Response result = newFixedLengthResponse(Response.Status.OK, mime,
                new FileInputStream(file), file.length());
        result.addHeader("Cache-Control", "no-store");
        if (attachment) {
            result.addHeader("Content-Disposition", "attachment; filename=\"" + file.getName() + "\"");
        }
        return result;
    }

    private static String safeName(String name) {
        if (name.contains("..") || name.contains("/") || name.contains("\\")) return "";
        return name;
    }

    private static Response json(String body) {
        return response(Response.Status.OK, "application/json; charset=utf-8", body);
    }

    private static Response jsonError(String message) {
        try {
            JSONObject object = new JSONObject();
            object.put("ok", false);
            object.put("error", message);
            return response(Response.Status.BAD_REQUEST, "application/json; charset=utf-8",
                    object.toString());
        } catch (Exception ignored) {
            return response(Response.Status.BAD_REQUEST, "application/json; charset=utf-8",
                    "{\"ok\":false}");
        }
    }

    private static Response response(Response.Status status, String mime, String body) {
        Response response = newFixedLengthResponse(status, mime, body);
        response.addHeader("X-Content-Type-Options", "nosniff");
        response.addHeader("Referrer-Policy", "no-referrer");
        return response;
    }

    private static String readAsset(Context context, String name) throws IOException {
        try (InputStream input = context.getAssets().open(name);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) output.write(buffer, 0, read);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static final class MjpegInputStream extends InputStream {
        private final FrameStore store;
        private byte[] chunk = new byte[0];
        private int position;
        private long version;

        MjpegInputStream(FrameStore store) {
            this.store = store;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int count = read(one, 0, 1);
            return count < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] destination, int offset, int length) throws IOException {
            if (position >= chunk.length) refill();
            int count = Math.min(length, chunk.length - position);
            System.arraycopy(chunk, position, destination, offset, count);
            position += count;
            return count;
        }

        private void refill() throws IOException {
            try {
                FrameStore.Frame frame = store.awaitAfter(version, 5000);
                if (frame == null) {
                    chunk = "\r\n".getBytes(StandardCharsets.US_ASCII);
                } else {
                    version = frame.version;
                    byte[] header = ("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: "
                            + frame.jpeg.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
                    chunk = new byte[header.length + frame.jpeg.length + 2];
                    System.arraycopy(header, 0, chunk, 0, header.length);
                    System.arraycopy(frame.jpeg, 0, chunk, header.length, frame.jpeg.length);
                    chunk[chunk.length - 2] = '\r';
                    chunk[chunk.length - 1] = '\n';
                }
                position = 0;
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IOException("stream interrupted", error);
            }
        }
    }

    private static final class H264InputStream extends InputStream {
        private final H264StreamStore.Session session;
        private byte[] chunk;
        private int position;

        H264InputStream(H264StreamStore store) throws IOException {
            session = store.openSession();
            ByteArrayOutputStream output = new ByteArrayOutputStream(16);
            DataOutputStream data = new DataOutputStream(output);
            data.writeInt(0x50433236); // PC26
            data.writeInt(2);
            data.writeInt(store.width());
            data.writeInt(store.height());
            data.flush();
            chunk = output.toByteArray();
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int count = read(one, 0, 1);
            return count < 0 ? -1 : one[0] & 0xff;
        }

        @Override public int read(byte[] destination, int offset, int length) throws IOException {
            if (position >= chunk.length) refill();
            int count = Math.min(length, chunk.length - position);
            System.arraycopy(chunk, position, destination, offset, count);
            position += count;
            return count;
        }

        private void refill() throws IOException {
            H264StreamStore.Packet packet = session.next();
            ByteArrayOutputStream output = new ByteArrayOutputStream(packet.data.length + 16);
            DataOutputStream data = new DataOutputStream(output);
            data.writeInt(packet.data.length);
            data.writeInt(packet.flags);
            data.writeLong(packet.presentationTimeUs);
            data.writeLong(packet.createdAtMs);
            data.write(packet.data);
            data.flush();
            chunk = output.toByteArray();
            position = 0;
        }

        @Override public void close() {
            session.close();
        }
    }
}
