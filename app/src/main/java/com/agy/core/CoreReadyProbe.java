package com.agy.core;

import android.content.Context;

import com.agy.util.CoreUrl;
import com.agy.util.ProcessUtils;

import java.net.HttpURLConnection;
import java.net.URL;

/** One-shot loopback HTTP probe of the embedded core origin (Antigravity 2.40–2.42+). */
public final class CoreReadyProbe {

    public static final long READY_TIMEOUT_MS = 60000;
    /** Re-probe gap while the core boots. */
    private static final long RETRY_SLEEP_MS = 60;

    private CoreReadyProbe() {
    }

    public static boolean probeOnce(Context context, int port) {
        HttpURLConnection connection = null;
        try {
            if (context == null) {
                return false;
            }
            URL url = new URL(CoreUrl.startUrl(port));
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(800);
            connection.setReadTimeout(800);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            connection.connect();

            int responseCode = connection.getResponseCode();
            return responseCode >= 100 && responseCode <= 599;
        } catch (Exception notReady) {
            ProcessUtils.sleep(RETRY_SLEEP_MS);
            return false;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }
}
