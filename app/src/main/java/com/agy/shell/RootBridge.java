package com.agy.shell;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Root (uid=0) execution bridge supporting Magisk, KernelSU, APatch, and system su.
 * Always strips LD_LIBRARY_PATH and LD_PRELOAD so glibc/Termux libraries never break su.
 */
public final class RootBridge {

    public static final String[] SU_CANDIDATES = {
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/vendor/bin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
            "/debug_ramdisk/su",
            "/product/bin/su"
    };

    private static volatile Boolean grantedCache;

    private RootBridge() {
    }

    public static final class Result {
        public final int exitCode;
        public final String stdout;
        public final String stderr;
        public final boolean timedOut;

        public Result(int exitCode, String stdout, String stderr, boolean timedOut) {
            this.exitCode = exitCode;
            this.stdout = stdout != null ? stdout : "";
            this.stderr = stderr != null ? stderr : "";
            this.timedOut = timedOut;
        }

        public boolean isOk() {
            return !timedOut && exitCode == 0;
        }
    }

    public static File findSuBinary() {
        for (String path : SU_CANDIDATES) {
            File f = new File(path);
            if (f.isFile() && f.canExecute()) {
                return f;
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null && !pathEnv.isEmpty()) {
            for (String dir : pathEnv.split(":")) {
                if (dir == null || dir.isEmpty()) continue;
                // Skip our own wrapper script in runtime/bin to avoid recursion.
                if (dir.endsWith("/runtime/bin") || dir.endsWith("/usr/bin")) continue;
                File candidate = new File(dir, "su");
                if (candidate.isFile() && candidate.canExecute()) {
                    return candidate;
                }
            }
        }
        return null;
    }

    public static boolean isBinaryAvailable() {
        return findSuBinary() != null;
    }

    public static boolean isGrantedCached() {
        Boolean cached = grantedCache;
        return cached != null && cached;
    }

    public static void refreshGrantStatus() {
        grantedCache = null;
    }

    /** Probes `su -c "id -u"` and caches whether root (uid=0) is granted. */
    public static boolean checkRootGranted(long timeoutMs) {
        Boolean cached = grantedCache;
        if (cached != null) {
            return cached;
        }
        File su = findSuBinary();
        if (su == null) {
            grantedCache = false;
            return false;
        }
        Result res = exec("id -u", null, timeoutMs > 0 ? timeoutMs : 15000);
        boolean granted = res.isOk() && "0".equals(res.stdout.trim());
        grantedCache = granted;
        return granted;
    }

    public static Result exec(String cmd, File cwd, long timeoutMs) {
        if (cmd == null || cmd.trim().isEmpty()) {
            return new Result(-1, "", "empty command", false);
        }
        File su = findSuBinary();
        if (su == null) {
            return new Result(-1, "", "su binary not found", false);
        }
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(su.getAbsolutePath(), "-c", cmd);
            if (cwd != null && cwd.isDirectory()) {
                pb.directory(cwd);
            }
            Map<String, String> env = pb.environment();
            env.remove("LD_LIBRARY_PATH");
            env.remove("LD_PRELOAD");
            proc = pb.start();

            final StringBuilder outBuf = new StringBuilder();
            final StringBuilder errBuf = new StringBuilder();
            final Process finalProc = proc;
            Thread tOut = new Thread(() -> drain(finalProc.getInputStream(), outBuf), "RootOut");
            Thread tErr = new Thread(() -> drain(finalProc.getErrorStream(), errBuf), "RootErr");
            tOut.start();
            tErr.start();

            boolean finished = proc.waitFor(timeoutMs > 0 ? timeoutMs : 30000, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return new Result(-1, outBuf.toString().trim(), errBuf.toString().trim() + "\n[root command timed out]", true);
            }
            int code = proc.exitValue();
            tOut.join(500);
            tErr.join(500);
            return new Result(code, outBuf.toString().trim(), errBuf.toString().trim(), false);
        } catch (Exception e) {
            return new Result(-1, "", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), false);
        } finally {
            if (proc != null) {
                proc.destroy();
            }
        }
    }

    private static void drain(InputStream in, StringBuilder buf) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (buf.length() > 0) {
                    buf.append('\n');
                }
                buf.append(line);
            }
        } catch (Exception ignored) {
        }
    }
}
