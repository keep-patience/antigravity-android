package com.agy.bridge;

import android.content.Context;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import com.agy.runtime.RuntimeManager;
import com.agy.shell.ShizukuBridge;
import com.agy.theme.ThemeManager;
import com.agy.ui.MainActivity;
import com.agy.ui.webview.PowertoolsBridgeProxy;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * Minimal, low-privilege JavaScript bridge for the app UI. It is visible to
 * embedded frames, so shell, notification, and arbitrary URL capabilities must
 * not be exposed here. Native-only getters below are intentionally unannotated.
 */
public final class AndroidBridge {

    private final Context appContext;
    private final UiBridge ui = new UiBridge();
    private final ThemeBridge themeBridge;
    private final EngineBridge engine;
    private final EngineConfigJson config;
    private final String blobBridgeToken = createBlobBridgeToken();
    private volatile WeakReference<MainActivity> activityRef;
    private volatile WeakReference<WebView> webViewRef;

    public AndroidBridge(Context context, RuntimeManager runtime,
                         ShizukuBridge shizuku, ThemeManager theme) {
        this.appContext = context.getApplicationContext();
        this.themeBridge = new ThemeBridge(theme);
        this.engine = new EngineBridge(runtime);
        this.config = new EngineConfigJson(appContext, runtime, engine, shizuku, themeBridge);
    }

    /** Host WebView reference used to deliver asynchronous Powertools RPC replies. */
    public void setWebView(WebView webView) {
        this.webViewRef = webView != null ? new WeakReference<WebView>(webView) : null;
    }

    /** Host activity, used to dismiss the native splash once the UI has painted. */
    public void setActivity(MainActivity activity) {
        this.activityRef = activity != null ? new WeakReference<MainActivity>(activity) : null;
        ui.setActivity(activity);
    }

    @JavascriptInterface
    public void onUiReady(String token) {
        if (matchesNativeBridgeToken(token)) {
            ui.onUiReady();
        }
    }

    @JavascriptInterface
    public void openDirectoryPicker() {
        final MainActivity act = activityRef != null ? activityRef.get() : MainActivity.activeActivity;
        if (act != null) {
            act.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    act.launchDirectoryPicker();
                }
            });
        }
    }

    @JavascriptInterface
    public void onUiError(String token, final String errorMessage) {
        if (matchesNativeBridgeToken(token)) {
            ui.onUiError(errorMessage);
        }
    }

    @JavascriptInterface
    public boolean setTheme(String mode) {
        return themeBridge.setTheme(mode);
    }

    @JavascriptInterface
    public boolean setThemeByUser(final String mode) {
        return themeBridge.setThemeByUser(mode);
    }

    @JavascriptInterface
    public void onVisualThemeChanged(String visual) {
        themeBridge.onVisualThemeChanged(visual);
    }

    @JavascriptInterface
    public String getTheme() {
        return themeBridge.getTheme();
    }

    @JavascriptInterface
    public boolean isDesktopMode() {
        return ui.isDesktopMode();
    }

    @JavascriptInterface
    public void setDesktopMode(boolean enabled) {
        ui.setDesktopMode(enabled);
    }

    // Native-only helpers used while preparing the trusted app document.
    public boolean isEngineReady() {
        return engine.isReady();
    }

    public int getEnginePort() {
        return engine.getPort();
    }

    public String getEngineBaseUrl() {
        return engine.getBaseUrl();
    }

    public String getCsrfToken() {
        return engine.getCsrfToken();
    }

    public String getConfig() {
        return config.get();
    }

    /** Native-only token inserted into the trusted top-level document. */
    public String getBlobBridgeToken() {
        return blobBridgeToken;
    }

    /** Forwards a Powertools RPC payload from the trusted top-level document to the Node sidecar. */
    @JavascriptInterface
    public void powertoolsRpc(String token, final String payloadJson) {
        if (!matchesNativeBridgeToken(token) || payloadJson == null || payloadJson.isEmpty()) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                int reqId = 0;
                boolean hasId = false;
                try {
                    JSONObject req = new JSONObject(payloadJson);
                    if (req.has("id")) {
                        reqId = req.getInt("id");
                        hasId = true;
                    }
                } catch (Exception ignored) {
                }
                final String rawResp = PowertoolsBridgeProxy.forwardRpc(appContext, payloadJson);
                String replyLiteral = rawResp;
                try {
                    JSONObject parsed = new JSONObject(rawResp);
                    if (parsed.has("id")) {
                        reqId = parsed.getInt("id");
                        hasId = true;
                    }
                    if (parsed.has("reply")) {
                        Object replyObj = parsed.get("reply");
                        if (replyObj == null || replyObj == JSONObject.NULL) {
                            replyLiteral = "null";
                        } else if (replyObj instanceof String) {
                            replyLiteral = JSONObject.quote((String) replyObj);
                        } else {
                            replyLiteral = replyObj.toString();
                        }
                    }
                } catch (Exception ignored) {
                }
                if (!hasId) {
                    return;
                }
                final int finalId = reqId;
                final String finalReply = replyLiteral;
                final WebView wv = webViewRef != null ? webViewRef.get() : null;
                if (wv != null) {
                    wv.post(new Runnable() {
                        @Override
                        public void run() {
                            wv.evaluateJavascript(
                                    "globalThis.__agyPowertoolsReceive && globalThis.__agyPowertoolsReceive("
                                            + finalId + "," + finalReply + ");",
                                    null);
                        }
                    });
                }
            }
        }, "PowertoolsRpc").start();
    }

    /** Saves a downloaded blob only for scripts holding the top-level document token. */
    @JavascriptInterface
    public void saveBlob(String token, String base64Data, String filename, String mimeType) {
        if (!matchesNativeBridgeToken(token)) {
            return;
        }
        final MainActivity act = activityRef != null ? activityRef.get() : MainActivity.activeActivity;
        if (act != null) {
            com.agy.ui.download.FileDownloader.handleBlobData(
                    act, base64Data, filename, mimeType);
        }
    }

    private boolean matchesNativeBridgeToken(String candidate) {
        if (candidate == null) {
            return false;
        }
        try {
            byte[] expected = blobBridgeToken.getBytes(Charset.forName("UTF-8"));
            byte[] actual = candidate.getBytes(Charset.forName("UTF-8"));
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String createBlobBridgeToken() {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        char[] hex = "0123456789abcdef".toCharArray();
        char[] encoded = new char[random.length * 2];
        for (int i = 0; i < random.length; i++) {
            int value = random[i] & 0xff;
            encoded[i * 2] = hex[value >>> 4];
            encoded[i * 2 + 1] = hex[value & 0x0f];
        }
        return new String(encoded);
    }
}
