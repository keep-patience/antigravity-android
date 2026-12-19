package com.agy.util;

import android.net.Uri;

/** Exact origin for the embedded core UI; a loopback hostname alone is not trusted. */
public final class TrustedCoreOrigin {

    private TrustedCoreOrigin() {
    }

    public static boolean matches(Uri uri, int expectedPort) {
        if (uri == null) {
            return false;
        }
        String scheme = uri.getScheme();
        return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                && "127.0.0.1".equals(uri.getHost())
                && uri.getUserInfo() == null
                && uri.getPort() == expectedPort;
    }
}
