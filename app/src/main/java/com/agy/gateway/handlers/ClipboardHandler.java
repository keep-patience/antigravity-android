package com.agy.gateway.handlers;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.util.Log;

import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe handler for Android clipboard read and write operations.
 */
public final class ClipboardHandler {

    private static final String TAG = "ClipboardHandler";
    private final Context context;
    private final Handler mainHandler;

    public ClipboardHandler(Context context) {
        this.context = context.getApplicationContext();
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    public JSONObject handle(JSONObject payload) {
        JSONObject resp = new JSONObject();
        try {
            String action = payload.optString("action", "set");

            if ("get".equalsIgnoreCase(action)) {
                AtomicReference<String> clipText = new AtomicReference<>("");
                CountDownLatch latch = new CountDownLatch(1);
                mainHandler.post(() -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null && cm.hasPrimaryClip()) {
                            ClipData clip = cm.getPrimaryClip();
                            if (clip != null && clip.getItemCount() > 0) {
                                CharSequence text = clip.getItemAt(0).getText();
                                if (text != null) {
                                    clipText.set(text.toString());
                                }
                            }
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "get clipboard failed: " + e.getMessage());
                    } finally {
                        latch.countDown();
                    }
                });
                latch.await(1500, TimeUnit.MILLISECONDS);
                resp.put("ok", true);
                resp.put("text", clipText.get());
                if (clipText.get().isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    resp.put("note", "Clipboard may be empty or restricted while app lacks foreground focus (Android 10-13+)");
                }
                return resp;
            }

            // Set
            final String text = payload.optString("text", "");
            final boolean sensitive = payload.optBoolean("sensitive", false);
            mainHandler.post(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        ClipData clip = ClipData.newPlainText("antigravity", text);
                        if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            PersistableBundle extras = new PersistableBundle();
                            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
                            clip.getDescription().setExtras(extras);
                        }
                        cm.setPrimaryClip(clip);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "set clipboard failed: " + e.getMessage());
                }
            });
            resp.put("ok", true);
            resp.put("length", text.length());
        } catch (Exception e) {
            Log.w(TAG, "clipboard error: " + e.getMessage());
            try {
                resp.put("ok", false);
                resp.put("error", e.getMessage());
            } catch (Exception ignored) {}
        }
        return resp;
    }
}
