package app.mediathek.phone;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Just enough of the Google Cast protocol (CASTV2) to start videos on Google's default media receiver, without Google
 * Play services. The TV keeps playing after the connection is closed. No Android classes, so it runs in unit tests.
 */
// shortcut: the protocol is not published by Google; if a Cast update breaks it, this is the place.
final class CastV2 {
    private static final String RECEIVER_APP = "CC1AD845";   // default media receiver
    private static final String CONNECTION = "urn:x-cast:com.google.cast.tp.connection";
    private static final String HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat";
    private static final String RECEIVER = "urn:x-cast:com.google.cast.receiver";
    private static final String MEDIA = "urn:x-cast:com.google.cast.media";
    private static final int QUEUE_MAX = 20;   // a message may not exceed 64 KiB
    private static final long LOAD_MS = 25000;

    private final DataInputStream in;
    private final DataOutputStream out;

    CastV2(InputStream in, OutputStream out) {
        this.in = new DataInputStream(in);
        this.out = new DataOutputStream(out);
    }

    /** Connects to a Cast device of the home network and plays; true once the device took the video. */
    static boolean play(String host, int port, JSONObject request) throws IOException, JSONException, GeneralSecurityException {
        // Cast devices use self-signed certificates; only public video addresses go over this connection.
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, new TrustManager[] {new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) { }
            @Override public void checkServerTrusted(X509Certificate[] chain, String type) { }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
        try (Socket plain = new Socket()) {
            plain.connect(new InetSocketAddress(host, port), 5000);
            try (Socket s = tls.getSocketFactory().createSocket(plain, host, port, true)) {
                s.setSoTimeout(10000);   // the device pings every 5 s
                return new CastV2(s.getInputStream(), s.getOutputStream()).load(request);
            }
        }
    }

    boolean load(JSONObject request) throws IOException, JSONException {
        long deadline = System.currentTimeMillis() + LOAD_MS;
        send("receiver-0", CONNECTION, new JSONObject().put("type", "CONNECT"));
        send("receiver-0", RECEIVER, new JSONObject().put("type", "LAUNCH").put("appId", RECEIVER_APP).put("requestId", 1));
        String app = null;
        boolean buffering = false;
        while (System.currentTimeMillis() < deadline) {
            String[] m;
            try {
                m = read();
            } catch (java.net.SocketTimeoutException e) {
                break;
            }
            JSONObject json = new JSONObject(m[2]);
            String type = json.optString("type");
            if (type.equals("PING")) {
                send(m[0], HEARTBEAT, new JSONObject().put("type", "PONG"));
            } else if (type.equals("LAUNCH_ERROR") || type.equals("LOAD_FAILED") || type.equals("LOAD_CANCELLED")
                    || type.equals("INVALID_REQUEST")) {
                return false;
            } else if (type.equals("RECEIVER_STATUS") && app == null) {
                app = transportId(json);
                if (app != null) {
                    send(app, CONNECTION, new JSONObject().put("type", "CONNECT"));
                    send(app, MEDIA, loadMessage(request));
                }
            } else if (type.equals("MEDIA_STATUS")) {
                JSONObject status = json.optJSONArray("status") == null ? null : json.optJSONArray("status").optJSONObject(0);
                if (status == null) continue;
                String state = status.optString("playerState");
                if (state.equals("PLAYING") || state.equals("PAUSED")) return true;
                if (state.equals("BUFFERING")) buffering = true;
                if (state.equals("IDLE") && status.optString("idleReason").equals("ERROR")) return false;
            }
        }
        return buffering;   // a slow stream that is still loading
    }

    private static String transportId(JSONObject receiverStatus) {
        JSONObject status = receiverStatus.optJSONObject("status");
        JSONArray apps = status == null ? null : status.optJSONArray("applications");
        for (int i = 0; apps != null && i < apps.length(); i++) {
            JSONObject a = apps.optJSONObject(i);
            if (a != null && RECEIVER_APP.equals(a.optString("appId"))) return a.optString("transportId", null);
        }
        return null;
    }

    /** One video, or the list from the picked one on; "single" = only the picked one, as on the phone without autoplay. */
    static JSONObject loadMessage(JSONObject request) throws JSONException {
        JSONArray urls = request.getJSONArray("urls"), titles = request.optJSONArray("titles");
        int start = Math.max(0, Math.min(request.optInt("start"), urls.length() - 1));
        int end = request.optBoolean("single") ? start + 1 : Math.min(urls.length(), start + QUEUE_MAX);
        boolean live = request.optBoolean("live");
        JSONArray items = new JSONArray();
        for (int i = start; i < end; i++) {
            String url = urls.getString(i);
            boolean hls = url.toLowerCase(java.util.Locale.ROOT).contains(".m3u8");
            JSONObject media = new JSONObject()
                    .put("contentId", url)
                    .put("contentType", hls ? "application/x-mpegURL" : "video/mp4")
                    .put("streamType", live ? "LIVE" : "BUFFERED")
                    .put("metadata", new JSONObject().put("metadataType", 0)
                            .put("title", titles == null ? "" : titles.optString(i)));
            items.put(new JSONObject().put("media", media).put("autoplay", true));
        }
        JSONObject message = new JSONObject().put("requestId", 2);
        if (items.length() == 1) {
            message.put("type", "LOAD").put("media", items.getJSONObject(0).get("media")).put("autoplay", true);
        } else {
            message.put("type", "QUEUE_LOAD").put("items", items).put("startIndex", 0).put("repeatMode", "REPEAT_OFF");
        }
        if (!live) message.put("currentTime", request.optLong("pos") / 1000.0);
        return message;
    }

    // ---- framing: 4 bytes length, then the CastMessage protobuf ----

    void send(String destination, String namespace, JSONObject payload) throws IOException {
        ByteArrayOutputStream m = new ByteArrayOutputStream();
        m.write(0x08);   // 1: protocol version
        m.write(0);
        string(m, 2, "sender-0");
        string(m, 3, destination);
        string(m, 4, namespace);
        m.write(0x28);   // 5: payload type "string"
        m.write(0);
        string(m, 6, payload.toString());
        out.writeInt(m.size());
        m.writeTo(out);
        out.flush();
    }

    private static void string(ByteArrayOutputStream m, int field, String value) {
        byte[] b = value.getBytes(StandardCharsets.UTF_8);
        m.write(field << 3 | 2);
        int n = b.length;
        for (; n > 127; n >>>= 7) m.write(n & 127 | 128);
        m.write(n);
        m.write(b, 0, b.length);
    }

    /** Next message as {source, namespace, payload}. */
    String[] read() throws IOException {
        int size = in.readInt();
        if (size < 0 || size > 1 << 20) throw new IOException("bad message size");
        byte[] b = new byte[size];
        in.readFully(b);
        String[] result = {"", "", "{}"};
        int[] at = {0};
        while (at[0] < size) {
            int key = (int) varint(b, at);
            if ((key & 7) == 0) {
                varint(b, at);
            } else if ((key & 7) == 2) {
                int n = (int) varint(b, at);
                if (n < 0 || n > size - at[0]) throw new IOException("bad field length");
                String value = new String(b, at[0], n, StandardCharsets.UTF_8);
                at[0] += n;
                if (key >> 3 == 2) result[0] = value;
                else if (key >> 3 == 4) result[1] = value;
                else if (key >> 3 == 6) result[2] = value;
            } else {
                throw new IOException("unexpected field");
            }
        }
        return result;
    }

    private static long varint(byte[] b, int[] at) throws IOException {
        long v = 0;
        for (int shift = 0; shift < 64 && at[0] < b.length; shift += 7) {
            byte x = b[at[0]++];
            v |= (long) (x & 127) << shift;
            if (x >= 0) return v;
        }
        throw new IOException("bad number");
    }
}
