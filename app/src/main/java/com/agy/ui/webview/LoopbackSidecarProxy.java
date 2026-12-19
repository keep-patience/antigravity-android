package com.agy.ui.webview;

import android.net.Uri;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import com.agy.BuildConfig;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Proxies loopback HTTP sidecar iframe requests (e.g. Swarm board, Powertools aux pane)
 * and attaches the captured per-port X-Sidecar-Token header.
 *
 * Necessary on Android WebView because cross-site Set-Cookie headers inside iframes
 * hosted under https://127.0.0.1:<enginePort> are blocked by Chromium cookie policy.
 */
public final class LoopbackSidecarProxy {

    private static final String TAG = "LoopbackSidecarProxy";
    private static final Set<String> HOP_BY_HOP = new HashSet<>(Arrays.asList(
            "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
            "te", "trailer", "transfer-encoding", "upgrade", "content-encoding", "content-length"
    ));

    private final ConcurrentHashMap<Integer, String> portTokens = new ConcurrentHashMap<>();

    public WebResourceResponse intercept(WebResourceRequest request, int enginePort) {
        if (request == null || request.getUrl() == null) {
            return null;
        }
        String method = request.getMethod();
        if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
            return null;
        }
        Uri uri = request.getUrl();
        if (!isLoopbackSidecarUri(uri, enginePort)) {
            return null;
        }
        int port = uri.getPort();
        String queryToken = uri.getQueryParameter("token");
        if (queryToken != null && !queryToken.trim().isEmpty()) {
            portTokens.put(port, queryToken.trim());
        }
        String token = portTokens.get(port);
        if (token == null || token.isEmpty()) {
            return null;
        }
        return proxyRequest(uri, method, request.getRequestHeaders(), token);
    }

    public static boolean isLoopbackSidecarUri(Uri uri, int enginePort) {
        if (uri == null || uri.getUserInfo() != null) {
            return false;
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme)) {
            return false;
        }
        String host = uri.getHost();
        if (!"localhost".equalsIgnoreCase(host) && !"127.0.0.1".equals(host)) {
            return false;
        }
        int port = uri.getPort();
        if (port <= 0 || port > 65535) {
            return false;
        }
        return port != enginePort && port != BuildConfig.GATEWAY_PORT;
    }

    private WebResourceResponse proxyRequest(Uri uri, String method, Map<String, String> reqHeaders, String token) {
        HttpURLConnection conn = null;
        try {
            int port = uri.getPort();
            String path = uri.getEncodedPath();
            if (path == null || path.isEmpty()) {
                path = "/";
            }
            String query = uri.getEncodedQuery();
            String targetUrl = "http://127.0.0.1:" + port + path + (query != null && !query.isEmpty() ? "?" + query : "");

            conn = (HttpURLConnection) new URL(targetUrl).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("X-Sidecar-Token", token);

            if (reqHeaders != null) {
                for (Map.Entry<String, String> e : reqHeaders.entrySet()) {
                    String k = e.getKey();
                    if (k == null) continue;
                    String lower = k.toLowerCase();
                    if (HOP_BY_HOP.contains(lower)
                            || "host".equals(lower)
                            || "if-none-match".equals(lower)
                            || "if-modified-since".equals(lower)
                            || "accept-encoding".equals(lower)) {
                        continue;
                    }
                    conn.setRequestProperty(k, e.getValue());
                }
            }
            String originalHost = uri.getHost();
            if ("localhost".equalsIgnoreCase(originalHost)) {
                conn.setRequestProperty("Host", "localhost:" + port);
            }

            int status = conn.getResponseCode();
            String reason = conn.getResponseMessage();
            if (reason == null || reason.isEmpty()) {
                reason = status >= 200 && status < 300 ? "OK" : "Error";
            }

            String contentType = conn.getContentType();
            String mime = "application/octet-stream";
            String charset = null;
            if (contentType != null && !contentType.isEmpty()) {
                String[] parts = contentType.split(";");
                mime = parts[0].trim();
                for (int i = 1; i < parts.length; i++) {
                    String p = parts[i].trim();
                    if (p.toLowerCase().startsWith("charset=")) {
                        charset = p.substring("charset=".length()).trim();
                    }
                }
            }

            Map<String, String> respHeaders = new HashMap<>();
            for (Map.Entry<String, List<String>> e : conn.getHeaderFields().entrySet()) {
                String key = e.getKey();
                if (key == null) continue;
                String lower = key.toLowerCase();
                if (HOP_BY_HOP.contains(lower) || "set-cookie".equals(lower)) continue;
                List<String> vals = e.getValue();
                if (vals != null && !vals.isEmpty()) {
                    respHeaders.put(key, vals.get(0));
                }
            }

            InputStream stream;
            if ("HEAD".equalsIgnoreCase(method)) {
                stream = new ByteArrayInputStream(new byte[0]);
                conn.disconnect();
            } else {
                stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
                if (stream == null) {
                    stream = new ByteArrayInputStream(new byte[0]);
                }
            }
            return new WebResourceResponse(mime, charset, status, reason, respHeaders, stream);
        } catch (Exception e) {
            Log.w(TAG, "sidecar proxy error for " + uri.getPath() + ": " + e.getMessage());
            if (conn != null) {
                conn.disconnect();
            }
            return null;
        }
    }
}
