package com.agy.runtime;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import com.agy.BuildConfig;
import com.agy.util.AssetUnpacker;
import com.agy.util.AtomicFileWriter;
import com.agy.util.IoUtil;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;

/**
 * Unpacks the bundled agy-powertools plugin into $HOME/.gemini/config/plugins/agy-powertools,
 * enables it non-destructively in $HOME/.gemini/config/config.json, and seeds Android-friendly
 * default settings without overwriting existing user preferences or analytics data.
 */
public final class PowertoolsInstaller {

    private static final String TAG = "PowertoolsInstaller";
    public static final String PLUGIN_NAME = "agy-powertools";
    public static final String PLUGIN_ASSET = "plugins/" + PLUGIN_NAME;
    private static final String MARKER_NAME = ".agy-android-bundle";

    private PowertoolsInstaller() {
    }

    public static void install(Context context, RuntimeManager rm) {
        try {
            File geminiDir = rm.getGeminiDir();
            File configDir = new File(geminiDir, "config");
            File pluginsDir = new File(configDir, "plugins");
            File targetDir = new File(pluginsDir, PLUGIN_NAME);
            String stamp = BuildConfig.APP_VERSION_NAME + "-" + BuildConfig.APP_VERSION_CODE + "-" + getLastUpdateTime(context);

            if (!isUpToDate(targetDir, stamp)) {
                if (!pluginsDir.exists() && !pluginsDir.mkdirs()) {
                    Log.w(TAG, "cannot create plugins directory: " + pluginsDir);
                    return;
                }
                Log.i(TAG, "installing bundled " + PLUGIN_NAME + " into " + targetDir);
                // Safe incremental wipe of plugin code dir only; never touch plugin_data.
                if (targetDir.exists()) {
                    deleteRecursively(targetDir);
                }
                AssetUnpacker.unpackTree(context.getAssets(), PLUGIN_ASSET, targetDir);
                AtomicFileWriter.writeText(new File(targetDir, MARKER_NAME), stamp + "\n");
                Log.i(TAG, "installed bundled " + PLUGIN_NAME);
            } else {
                Log.i(TAG, PLUGIN_NAME + " already up to date");
            }

            ensurePluginEnabledInConfig(new File(configDir, "config.json"));
            seedDefaultSettings(new File(rm.getGeminiDir(), "antigravity/plugin_data/" + PLUGIN_NAME + "/settings.json"));
        } catch (Throwable t) {
            // Never block core startup if plugin bundling fails on a stripped build.
            Log.w(TAG, "Powertools install skipped/failed: " + t.getMessage());
        }
    }

    private static boolean isUpToDate(File targetDir, String expectedStamp) {
        File marker = new File(targetDir, MARKER_NAME);
        File manifest = new File(targetDir, "plugin.json");
        if (!marker.isFile() || !manifest.isFile()) {
            return false;
        }
        try {
            String actual = IoUtil.readAll(new FileInputStream(marker), "UTF-8").trim();
            return expectedStamp.equals(actual);
        } catch (Exception e) {
            return false;
        }
    }

    private static void ensurePluginEnabledInConfig(File configFile) {
        try {
            File parent = configFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            JSONObject root;
            if (configFile.isFile() && configFile.length() > 0) {
                String existing = IoUtil.readAll(new FileInputStream(configFile), "UTF-8").trim();
                root = existing.isEmpty() ? new JSONObject() : new JSONObject(existing);
            } else {
                root = new JSONObject();
            }
            JSONObject plugins = root.optJSONObject("plugins");
            if (plugins == null) {
                plugins = new JSONObject();
                root.put("plugins", plugins);
            }
            if (!plugins.has(PLUGIN_NAME)) {
                JSONObject entry = new JSONObject();
                entry.put("enabled", true);
                plugins.put(PLUGIN_NAME, entry);
                AtomicFileWriter.writeText(configFile, root.toString(2) + "\n");
                Log.i(TAG, "enabled " + PLUGIN_NAME + " in config.json");
            }
        } catch (Throwable t) {
            Log.w(TAG, "cannot update config.json for " + PLUGIN_NAME + ": " + t.getMessage());
        }
    }

    private static void seedDefaultSettings(File settingsFile) {
        try {
            if (settingsFile.isFile() && settingsFile.length() > 0) {
                return;
            }
            File parent = settingsFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            JSONObject defaults = new JSONObject();
            defaults.put("enabled", true);
            defaults.put("proxyEnabled", false);
            defaults.put("autoUpdateCheck", false);
            defaults.put("macAutoRelaunch", false);
            defaults.put("localHtmlPreview", false);
            AtomicFileWriter.writeText(settingsFile, defaults.toString(2) + "\n");
            Log.i(TAG, "seeded default Powertools settings at " + settingsFile);
        } catch (Throwable t) {
            Log.w(TAG, "cannot seed Powertools settings: " + t.getMessage());
        }
    }

    @SuppressWarnings("deprecation")
    private static long getLastUpdateTime(Context context) {
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo info;
            if (Build.VERSION.SDK_INT >= 33) {
                info = pm.getPackageInfo(context.getPackageName(), PackageManager.PackageInfoFlags.of(0));
            } else {
                info = pm.getPackageInfo(context.getPackageName(), 0);
            }
            return info != null ? info.lastUpdateTime : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        file.delete();
    }
}
