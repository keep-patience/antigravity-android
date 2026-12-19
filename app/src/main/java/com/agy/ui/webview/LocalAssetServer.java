package com.agy.ui.webview;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import com.agy.bridge.AndroidBridge;
import com.agy.theme.ThemeManager;
import com.agy.util.IoUtil;
import com.agy.util.MimeTypes;
import com.agy.util.TrustedCoreOrigin;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Intercepts only:
 * 1) /__agy_powertools__/* -> PowertoolsBridgeProxy
 * 2) /__agy_android__/*    -> extracted Android web shims (startup_ready, stream recovery, Powertools loader)
 * 3) Root HTML (/ or /index.html) -> live proxy from language_server with Android boot script injected
 * 4) /main.js              -> live proxy with closed-scope bridge helper injected (for Powertools)
 *
 * Every other loopback request falls through to language_server directly so its
 * bundled UI and ConnectRPC schema stay 100% matched.
 */
public final class LocalAssetServer {

    private static final String TAG = "LocalAssetServer";
    private static final String ANDROID_SHIM_PREFIX = "/__agy_android__/";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static final String SCOPE_BRIDGE_SNIPPET =
            ";globalThis.__agyAndroidScopeBridge={"
            + "exportNames:function(ns){var o=globalThis.__agyScopeExports||(globalThis.__agyScopeExports=Object.create(null)),c=0;"
            + "for(var i=0;i<ns.length;i++){var n=ns[i];if(!/^[A-Za-z_$][\\w$]*$/.test(n))continue;"
            + "try{var v=eval(n);if(typeof v==='function'||(v&&typeof v==='object'&&!Array.isArray(v))){o[n]=v;c++;}}catch(_){}}return c;},"
            + "installHooks:function(ns){var h=[],r=[],f=[],"
            + "o=globalThis.__agyScopeOriginals||(globalThis.__agyScopeOriginals=Object.create(null)),"
            + "hk=globalThis.__agyScopeHooks||(globalThis.__agyScopeHooks=Object.create(null)),"
            + "tr=globalThis.__agyScopeTrampolines||(globalThis.__agyScopeTrampolines=Object.create(null));"
            + "for(var i=0;i<ns.length;i++){var n=ns[i];if(!/^[A-Za-z_$][\\w$]*$/.test(n)){f.push(n);continue;}"
            + "if(Object.prototype.hasOwnProperty.call(tr,n)&&typeof o[n]==='function'){hk[n]=o[n];r.push(n);continue;}"
            + "try{var fn=eval(n);if(typeof fn!=='function'){f.push(n);continue;}o[n]=fn;hk[n]=fn;"
            + "tr[n]=(function(k,orig){return function(){var a=hk[k];return(typeof a==='function'?a:orig).apply(this,arguments);};})(n,fn);"
            + "eval(n+'=globalThis.__agyScopeTrampolines['+JSON.stringify(n)+']');h.push(n);}catch(_){f.push(n);}}"
            + "return{ok:h.length>0||r.length>0,hooked:h,reused:r,failed:f};}};";

    public WebResourceResponse intercept(Context context, WebResourceRequest request,
                                         AndroidBridge bridge, ThemeManager theme) {
        if (request == null || request.getUrl() == null) {
            return null;
        }
        return intercept(context, request.getUrl(), request.getMethod(),
                request.isForMainFrame(), request.getRequestHeaders(), bridge, theme);
    }

    public WebResourceResponse intercept(Context context, Uri uri, String method, int enginePort) {
        return intercept(context, uri, method, false, null, null, null, enginePort);
    }

    public WebResourceResponse intercept(Context context, Uri uri, String method,
                                         boolean isForMainFrame, Map<String, String> reqHeaders,
                                         AndroidBridge bridge, ThemeManager theme) {
        int port = bridge != null ? bridge.getEnginePort() : -1;
        return intercept(context, uri, method, isForMainFrame, reqHeaders, bridge, theme, port);
    }

    private WebResourceResponse intercept(Context context, Uri uri, String method,
                                          boolean isForMainFrame, Map<String, String> reqHeaders,
                                          AndroidBridge bridge, ThemeManager theme, int enginePort) {
        if (uri == null || !"GET".equalsIgnoreCase(method)) {
            return null;
        }
        if (!TrustedCoreOrigin.matches(uri, enginePort)) {
            return null;
        }
        String path = uri.getPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        // Do not intercept RPC or streaming API endpoints
        if (path.startsWith("/exa.") || path.startsWith("/jetski.") || path.contains("Service")
                || path.contains("connect-websocket")) {
            return null;
        }

        // 1. Powertools loopback bridge endpoints
        if (path.startsWith(PowertoolsBridgeProxy.PREFIX)) {
            return PowertoolsBridgeProxy.intercept(context, uri, method);
        }

        // 2. Android host web shims
        if (path.startsWith(ANDROID_SHIM_PREFIX)) {
            return serveAndroidShim(context, path.substring(ANDROID_SHIM_PREFIX.length()));
        }

        // 3. Root HTML document injection
        if (bridge != null && isForMainFrame && ("/".equals(path) || "/index.html".equals(path))) {
            return proxyAndInjectRootHtml(uri, reqHeaders, bridge, theme);
        }

        // 4. Main JS bundle closed-scope bridge injection for Powertools
        if (bridge != null && "/main.js".equals(path)) {
            return proxyAndInjectMainJs(uri, reqHeaders);
        }

        return null;
    }

    private WebResourceResponse serveAndroidShim(Context context, String name) {
        if (name == null || name.isEmpty() || name.contains("..") || name.contains("/") || name.contains("\\")) {
            return null;
        }
        File webDir = new File(context.getFilesDir(), "web");
        File candidate = "startup_ready.js".equals(name)
                ? new File(webDir, "generated/patches/startup_ready.js")
                : new File(webDir, "android-shims/" + name);
        if (!candidate.isFile()) {
            candidate = new File(webDir, "android-shims/" + name);
        }
        if (!candidate.isFile() || !candidate.canRead()) {
            return null;
        }
        try {
            String mime = MimeTypes.getMimeType(candidate.getName());
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "no-store");
            headers.put("Content-Length", String.valueOf(candidate.length()));
            InputStream bis = new BufferedInputStream(new FileInputStream(candidate), 32 * 1024);
            return new WebResourceResponse(mime, "UTF-8", 200, "OK", headers, bis);
        } catch (Exception e) {
            Log.w(TAG, "failed to serve android shim " + name, e);
            return null;
        }
    }

    private WebResourceResponse proxyAndInjectRootHtml(Uri uri, Map<String, String> reqHeaders,
                                                       AndroidBridge bridge, ThemeManager theme) {
        HttpURLConnection conn = null;
        try {
            conn = openLoopback(uri, reqHeaders);
            int status = conn.getResponseCode();
            if (status != 200) {
                return null; // Let WebView load directly if redirect/error/auth required
            }
            String contentType = conn.getContentType();
            if (contentType == null || !contentType.toLowerCase().contains("text/html")) {
                return null;
            }
            String html = IoUtil.readAll(conn.getInputStream(), "UTF-8");
            String injected = AppHtmlInjector.injectCoreHtml(html, bridge, theme);
            Map<String, String> respHeaders = copySafeHeaders(conn);
            respHeaders.put("Cache-Control", "no-store");
            return new WebResourceResponse("text/html", "UTF-8", 200, "OK", respHeaders,
                    new ByteArrayInputStream(injected.getBytes(UTF8)));
        } catch (Exception e) {
            Log.w(TAG, "root HTML injection fallback: " + e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private WebResourceResponse proxyAndInjectMainJs(Uri uri, Map<String, String> reqHeaders) {
        HttpURLConnection conn = null;
        try {
            conn = openLoopback(uri, reqHeaders);
            int status = conn.getResponseCode();
            if (status != 200) {
                return null;
            }
            String js = IoUtil.readAll(conn.getInputStream(), "UTF-8");
            String patched = injectScopeBridgeIntoIife(js);
            Map<String, String> respHeaders = copySafeHeaders(conn);
            respHeaders.put("Cache-Control", "no-store");
            return new WebResourceResponse("application/javascript", "UTF-8", 200, "OK", respHeaders,
                    new ByteArrayInputStream(patched.getBytes(UTF8)));
        } catch (Exception e) {
            Log.w(TAG, "main.js scope bridge injection fallback: " + e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static String injectScopeBridgeIntoIife(String js) {
        if (js == null || js.isEmpty() || js.contains("__agyAndroidScopeBridge")) {
            return js;
        }
        // Handle optional trailing sourceMappingURL comment
        int tailEnd = js.length();
        int smIdx = js.lastIndexOf("//# sourceMappingURL=");
        if (smIdx > 0 && js.length() - smIdx < 512) {
            tailEnd = smIdx;
        }
        // Trim trailing whitespace before inspecting IIFE closing token
        int trimmedEnd = tailEnd;
        while (trimmedEnd > 0 && Character.isWhitespace(js.charAt(trimmedEnd - 1))) {
            trimmedEnd--;
        }
        String[] closers = {
                "}).call(this);",
                "}).call(this)",
                "}).call(globalThis);",
                "}).call(globalThis)",
                "})();",
                "})()",
                "}());",
                "}())"
        };
        for (String closer : closers) {
            if (trimmedEnd >= closer.length()
                    && js.regionMatches(trimmedEnd - closer.length(), closer, 0, closer.length())) {
                int insertAt = trimmedEnd - closer.length();
                return js.substring(0, insertAt) + SCOPE_BRIDGE_SNIPPET + js.substring(insertAt);
            }
        }
        return js;
    }

    private HttpURLConnection openLoopback(Uri uri, Map<String, String> reqHeaders) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(uri.toString()).openConnection();
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(20000);
        conn.setInstanceFollowRedirects(false);
        if (reqHeaders != null) {
            for (Map.Entry<String, String> e : reqHeaders.entrySet()) {
                String k = e.getKey();
                if (k == null) continue;
                String lower = k.toLowerCase();
                if ("accept-encoding".equals(lower) || "if-none-match".equals(lower)
                        || "if-modified-since".equals(lower) || "host".equals(lower)) {
                    continue;
                }
                conn.setRequestProperty(k, e.getValue());
            }
        }
        String cookies = CookieManager.getInstance().getCookie(uri.toString());
        if (cookies != null && !cookies.isEmpty()) {
            conn.setRequestProperty("Cookie", cookies);
        }
        return conn;
    }

    private Map<String, String> copySafeHeaders(HttpURLConnection conn) {
        Map<String, String> headers = new HashMap<>();
        for (Map.Entry<String, List<String>> e : conn.getHeaderFields().entrySet()) {
            String key = e.getKey();
            if (key == null) continue;
            String lower = key.toLowerCase();
            if ("content-length".equals(lower) || "content-encoding".equals(lower)
                    || "transfer-encoding".equals(lower) || "connection".equals(lower)
                    || "content-security-policy".equals(lower)
                    || "etag".equals(lower) || "cache-control".equals(lower)) {
                continue;
            }
            List<String> values = e.getValue();
            if (values != null && !values.isEmpty()) {
                headers.put(key, values.get(0));
            }
        }
        return headers;
    }
}
