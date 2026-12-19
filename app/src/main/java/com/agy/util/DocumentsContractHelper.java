package com.agy.util;

import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.util.Log;

import java.io.File;

/**
 * Resolves Storage Access Framework (SAF) tree URIs to real filesystem paths,
 * including Android 13 Downloads provider formats (raw:, msf:, msd:, numeric IDs).
 */
public final class DocumentsContractHelper {

    private static final String TAG = "DocumentsContractHelper";

    private DocumentsContractHelper() {
    }

    public static String resolveTreeUriToPath(Context context, Uri treeUri) {
        if (treeUri == null) {
            return null;
        }
        try {
            String documentId = DocumentsContract.getTreeDocumentId(treeUri);
            if (documentId == null) {
                return null;
            }
            String authority = treeUri.getAuthority();
            String baseStorage = Environment.getExternalStorageDirectory().getAbsolutePath();

            // Android 10–13 Downloads provider may return raw:/storage/... directly.
            if (documentId.startsWith("raw:")) {
                String rawPath = documentId.substring("raw:".length());
                return rawPath.isEmpty() ? null : rawPath;
            }

            // Format is often "primary:Documents/my-project" or "<volume-uuid>:folder"
            if (documentId.startsWith("primary:")) {
                String subPath = documentId.substring("primary:".length());
                if (subPath.startsWith("/")) {
                    subPath = subPath.substring(1);
                }
                return subPath.isEmpty() ? baseStorage : new File(baseStorage, subPath).getAbsolutePath();
            }

            // Android 11–13 MediaStore virtual document IDs (msf:/msd:) cannot be mapped by naive concat.
            if (documentId.startsWith("msf:") || documentId.startsWith("msd:")) {
                File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (downloads != null && downloads.isDirectory()) {
                    Log.w(TAG, "msf/msd tree URI cannot map to a direct subdir; using Downloads root");
                    return downloads.getAbsolutePath();
                }
                return null;
            }

            // Downloads provider numeric document IDs (Issue #41).
            if ("com.android.providers.downloads.documents".equals(authority)
                    && documentId.matches("\\d+")) {
                File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (downloads != null && downloads.isDirectory()) {
                    File candidate = new File(downloads, documentId);
                    if (candidate.exists()) {
                        return candidate.getAbsolutePath();
                    }
                    Log.w(TAG, "numeric Downloads tree ID " + documentId + " not resolvable directly; using Downloads root");
                    return downloads.getAbsolutePath();
                }
                return null;
            }

            String[] parts = documentId.split(":");
            if (parts.length > 1) {
                String volume = parts[0];
                String subPath = parts[1];
                if (subPath.startsWith("/")) {
                    subPath = subPath.substring(1);
                }
                if ("primary".equalsIgnoreCase(volume)) {
                    return subPath.isEmpty() ? baseStorage : new File(baseStorage, subPath).getAbsolutePath();
                }
                File external = new File("/storage/" + volume + "/" + subPath);
                if (external.exists()) {
                    return external.getAbsolutePath();
                }
                return subPath.isEmpty() ? baseStorage : new File(baseStorage, subPath).getAbsolutePath();
            }

            String cleanDocId = documentId.startsWith("/") ? documentId.substring(1) : documentId;
            if (cleanDocId.isEmpty()) {
                return baseStorage;
            }
            File resolved = new File(baseStorage, cleanDocId);
            if (resolved.exists()) {
                return resolved.getAbsolutePath();
            }
            Log.w(TAG, "tree document ID did not match an existing path: " + documentId);
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "Error resolving tree uri to path: " + treeUri, t);
            return null;
        }
    }
}
