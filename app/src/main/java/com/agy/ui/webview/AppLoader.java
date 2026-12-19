package com.agy.ui.webview;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import android.webkit.WebView;

import com.agy.bridge.AndroidBridge;
import com.agy.theme.ThemeManager;
import com.agy.util.CoreUrl;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Loads the UI bundled by the active language server (2.41+/2.42+).
 * Mints the short-lived bootstrap token via POST /auth/mint with the
 * session CSRF header and opens the core's loopback HTTP origin directly so
 * its HTML, JS bundles, and ConnectRPC schema stay 100% matched.
 */
public final class AppLoader {

    private static final String TAG = "WebViewHost";

    private AppLoader() {
    }

    public static void load(Context context, WebView webView, ThemeManager theme,
                            AndroidBridge bridge) {
        final int port = bridge.getEnginePort();
        if (theme != null) {
            theme.applyToWebView(webView);
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                String origin = CoreUrl.startUrl(port);
                String bootstrap = mintBootstrapToken(origin, bridge.getCsrfToken());
                final String target = bootstrap == null ? origin : origin + "#t=" + bootstrap;
                webView.post(new Runnable() {
                    @Override
                    public void run() {
                        webView.loadUrl(target);
                    }
                });
            }
        }, "CoreUiBootstrap").start();
    }

    private static String mintBootstrapToken(String origin, String csrfToken) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(origin + "auth/mint").openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("x-codeium-csrf-token", csrfToken);
            try (OutputStream output = connection.getOutputStream()) {
                output.write("{}".getBytes("UTF-8"));
            }
            if (connection.getResponseCode() != 200) {
                Log.w(TAG, "UI bootstrap endpoint returned " + connection.getResponseCode());
                return null;
            }
            InputStream input = connection.getInputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int read;
            while ((read = input.read(buffer)) != -1 && bytes.size() < 16 * 1024) {
                bytes.write(buffer, 0, read);
            }
            input.close();
            String token = new JSONObject(bytes.toString("UTF-8")).optString("bootstrapToken", "");
            return token.isEmpty() ? null : Uri.encode(token);
        } catch (Exception e) {
            Log.w(TAG, "cannot mint UI bootstrap token", e);
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }
}
