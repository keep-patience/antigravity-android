package com.agy.shell;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates the highest available Android privilege tier:
 * Root (uid=0 via su) -> Shizuku (uid=2000 via rish) -> App sandbox.
 *
 * Also performs one-time best-effort privilege bootstrapping on launch
 * (storage/notification grants, Doze whitelist, and Android 12-13+ phantom
 * process killer relaxation when Root is available).
 */
public final class PrivilegeManager {

    private static final String TAG = "PrivilegeManager";
    private static final AtomicBoolean BOOTSTRAPPED = new AtomicBoolean(false);

    private PrivilegeManager() {
    }

    public static void bootstrapAsync(Context context) {
        if (context == null || !BOOTSTRAPPED.compareAndSet(false, true)) {
            return;
        }
        final Context appContext = context.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                bootstrap(appContext);
            } catch (Throwable err) {
                Log.w(TAG, "privilege bootstrap warning: " + err.getMessage());
            }
        }, "PrivilegeBootstrap");
        t.setDaemon(true);
        t.start();
    }

    private static void bootstrap(Context appContext) {
        String pkg = appContext.getPackageName();
        File files = appContext.getFilesDir();

        if (RootBridge.checkRootGranted(15000)) {
            Log.i(TAG, "Root (uid=0) granted; applying Android 13 privilege optimizations for " + pkg);
            if (Build.VERSION.SDK_INT >= 33) {
                RootBridge.exec("pm grant " + pkg + " android.permission.POST_NOTIFICATIONS", files, 5000);
            }
            RootBridge.exec("appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow", files, 5000);
            RootBridge.exec("dumpsys deviceidle whitelist +" + pkg, files, 5000);
            // Prevent Android 12–13+ Phantom Process Killer from terminating core/node/python.
            RootBridge.exec("device_config put activity_manager max_phantom_processes 2147483647", files, 5000);
            RootBridge.exec("settings put global settings_enable_monitor_phantom_procs false", files, 5000);
            return;
        }

        ShizukuBridge shizuku = new ShizukuBridge(appContext);
        if (shizuku.isAvailable()) {
            Log.i(TAG, "Root unavailable; applying Shizuku (uid=2000) grants for " + pkg);
            if (Build.VERSION.SDK_INT >= 33) {
                shizuku.exec("pm grant " + pkg + " android.permission.POST_NOTIFICATIONS");
            }
            shizuku.exec("appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow");
            shizuku.exec("dumpsys deviceidle whitelist +" + pkg);
        } else {
            Log.i(TAG, "Running in standard app sandbox (neither Root nor Shizuku active)");
        }
    }

    public static String getPrivilegeMode(Context context) {
        if (RootBridge.isGrantedCached()) {
            return "root";
        }
        if (context != null && new ShizukuBridge(context).isAvailable()) {
            return "shizuku";
        }
        return "sandbox";
    }

    public static JSONObject statusJson(Context context) {
        JSONObject obj = new JSONObject();
        try {
            File su = RootBridge.findSuBinary();
            boolean rootGranted = RootBridge.isGrantedCached();
            boolean shizukuAvail = context != null && new ShizukuBridge(context).isAvailable();
            obj.put("ok", true);
            obj.put("root_binary", su != null);
            obj.put("su_path", su != null ? su.getAbsolutePath() : JSONObject.NULL);
            obj.put("root_granted", rootGranted);
            obj.put("shizuku_available", shizukuAvail);
            obj.put("highest_mode", getPrivilegeMode(context));
        } catch (Exception ignored) {
        }
        return obj;
    }
}
