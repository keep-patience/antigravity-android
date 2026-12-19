package com.agy.ui.webview;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import android.webkit.WebResourceResponse;

import com.agy.util.IoUtil;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;

/**
 * Bridges WebView same-origin requests under /__agy_powertools__/* and
 * AndroidBridge.powertoolsRpc(...) calls to the Powertools Node sidecar's
 * loopback HTTP bridge (described by android-bridge.json).
 */
public final class PowertoolsBridgeProxy {

    private static final String TAG = "PowertoolsBridge";
    public static final String PREFIX = "/__agy_powertools__/";
    private static final String BRIDGE_REL = ".gemini/antigravity/plugin_data/agy-powertools/android-bridge.json";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    public static final class Descriptor {
        public final int port;
        public final String token;
        public final int pid;

        Descriptor(int port, String token, int pid) {
            this.port = port;
            this.token = token;
            this.pid = pid;
        }
    }

    private PowertoolsBridgeProxy() {
    }

    public static Descriptor readDescriptor(Context context) {
        try {
            File file = new File(context.getFilesDir(), BRIDGE_REL);
            if (!file.isFile() || file.length() == 0) {
                return null;
            }
            String raw = IoUtil.readAll(new FileInputStream(file), "UTF-8");
            JSONObject obj = new JSONObject(raw);
            int port = obj.optInt("port", 0);
            String token = obj.optString("token", "");
            int pid = obj.optInt("pid", 0);
            if (port <= 0 || port > 65535 || token.isEmpty()) {
                return null;
            }
            return new Descriptor(port, token, pid);
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isNodeInstalled(Context context) {
        File files = context.getFilesDir();
        return new File(files, "usr/bin/node").isFile()
                || new File(files, "runtime/bin/node").isFile();
    }

    public static WebResourceResponse intercept(Context context, Uri uri, String method) {
        if (uri == null || !"GET".equalsIgnoreCase(method)) {
            return null;
        }
        String path = uri.getPath();
        if (path == null || !path.startsWith(PREFIX)) {
            return null;
        }
        String action = path.substring(PREFIX.length());
        if ("status".equals(action)) {
            return handleStatus(context);
        }
        if ("native-source.js".equals(action)) {
            return handleNativeSource(context, uri);
        }
        if ("events".equals(action)) {
            return handleEvents(context, uri);
        }
        return jsonResponse(404, "{\"ok\":false,\"error\":\"unknown powertools endpoint\"}");
    }

    private static WebResourceResponse handleStatus(Context context) {
        try {
            Descriptor d = readDescriptor(context);
            boolean nodeReady = isNodeInstalled(context);
            boolean bridgeAlive = d != null && probeHealth(d);
            JSONObject status = new JSONObject();
            status.put("ready", bridgeAlive);
            status.put("nodeInstalled", nodeReady);
            status.put("bridgePort", d != null ? d.port : 0);
            if (!nodeReady) {
                status.put("reason", "nodejs_installing");
            } else if (!bridgeAlive) {
                status.put("reason", "sidecar_starting");
            }
            return jsonResponse(200, status.toString());
        } catch (Exception e) {
            return jsonResponse(500, "{\"ready\":false,\"error\":\"status_error\"}");
        }
    }

    private static boolean probeHealth(Descriptor d) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("http://127.0.0.1:" + d.port + "/bridge/health").openConnection();
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(2000);
            conn.setRequestProperty("Authorization", "Bearer " + d.token);
            return conn.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static WebResourceResponse handleNativeSource(Context context, Uri uri) {
        Descriptor d = readDescriptor(context);
        if (d == null) {
            return jsResponse(503, "console.warn('[AGY Powertools] bridge not ready');");
        }
        HttpURLConnection conn = null;
        try {
            String origin = uri.getQueryParameter("origin");
            if (origin == null) origin = "";
            String target = "http://127.0.0.1:" + d.port + "/bridge/native-source.js?origin="
                    + URLEncoder.encode(origin, "UTF-8");
            conn = (HttpURLConnection) new URL(target).openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("Authorization", "Bearer " + d.token);
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) {
                return jsResponse(code, "");
            }
            String body = IoUtil.readAll(in, "UTF-8");
            return jsResponse(code, body);
        } catch (Exception e) {
            Log.w(TAG, "native-source proxy failed: " + e.getMessage());
            return jsResponse(502, "console.error('[AGY Powertools] failed to load native bundle');");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static WebResourceResponse handleEvents(Context context, Uri uri) {
        Descriptor d = readDescriptor(context);
        if (d == null) {
            return jsonResponse(200, "{\"ok\":true,\"events\":[]}");
        }
        HttpURLConnection conn = null;
        try {
            String since = uri.getQueryParameter("since");
            if (since == null || since.isEmpty()) since = "0";
            String target = "http://127.0.0.1:" + d.port + "/bridge/events?since="
                    + URLEncoder.encode(since, "UTF-8");
            conn = (HttpURLConnection) new URL(target).openConnection();
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("Authorization", "Bearer " + d.token);
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) {
                return jsonResponse(200, "{\"ok\":true,\"events\":[]}");
            }
            return jsonResponse(code, IoUtil.readAll(in, "UTF-8"));
        } catch (Exception e) {
            return jsonResponse(200, "{\"ok\":true,\"events\":[]}");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Executes an authenticated RPC POST from AndroidBridge.powertoolsRpc on a worker thread. */
    public static String forwardRpc(Context context, String payloadJson) {
        Descriptor d = readDescriptor(context);
        if (d == null) {
            return "{\"error\":\"Powertools sidecar bridge not ready\"}";
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("http://127.0.0.1:" + d.port + "/bridge/rpc").openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(35000);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + d.token);
            byte[] bytes = payloadJson.getBytes(UTF8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
                out.flush();
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) {
                return "{\"error\":\"HTTP " + code + "\"}";
            }
            return IoUtil.readAll(in, "UTF-8");
        } catch (Exception e) {
            return "{\"error\":" + JSONObject.quote(e.getMessage() != null ? e.getMessage() : "rpc_failed") + "}";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static WebResourceResponse jsonResponse(int status, String body) {
        return response(status, "application/json", body);
    }

    private static WebResourceResponse jsResponse(int status, String body) {
        return response(status, "application/javascript", body);
    }

    private static WebResourceResponse response(int status, String mime, String body) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        headers.put("X-Content-Type-Options", "nosniff");
        String reason = status >= 200 && status < 300 ? "OK" : "Error";
        return new WebResourceResponse(mime, "UTF-8", status, reason, headers,
                new ByteArrayInputStream(body.getBytes(UTF8)));
    }
}
