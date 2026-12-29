package com.rea.tools;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Pure native Android file staging, streaming hashing (SHA-256/SHA-1/MD5),
 * offline APK/ZIP inspection, code snippet storage, and website URL manager.
 */
public class TargetStore {
    private static final String PREFS_NAME = "rea_tools_prefs";
    private static final String TARGETS_KEY = "uploaded_targets_v1";
    private static final long MAX_STAGE_BYTES = 150L * 1024L * 1024L;
    private static final int MAX_PREVIEW_BYTES = 16 * 1024;
    private static final int MAX_ZIP_ENTRIES_LISTED = 80;

    private final Context context;

    public TargetStore(Context context) {
        this.context = context.getApplicationContext();
    }

    public File getUploadsDir() {
        File dir = new File(context.getFilesDir(), "uploads");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public synchronized List<JSONObject> listTargets() {
        JSONArray arr = loadArray();
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj != null) out.add(obj);
        }
        return out;
    }

    public synchronized JSONObject findById(String id) {
        JSONArray arr = loadArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj != null && id != null && id.equals(obj.optString("id"))) return obj;
        }
        return null;
    }

    public JSONObject stageUri(Uri uri) throws Exception {
        String displayName = queryDisplayName(uri);
        String safeName = sanitizeFilename(displayName);
        String mime = context.getContentResolver().getType(uri);
        if (mime == null || mime.isEmpty()) mime = "application/octet-stream";

        String id = UUID.randomUUID().toString();
        File dest = new File(getUploadsDir(), id + "_" + safeName);
        long total = 0;
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(dest)) {
            if (in == null) throw new IllegalStateException("Cannot open selected file");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_STAGE_BYTES) {
                    dest.delete();
                    throw new IllegalStateException("File exceeds 150 MB local staging limit");
                }
                out.write(buf, 0, n);
            }
        }
        String kind = classifyKind(safeName, mime);
        JSONObject record = inspectFileRecord(id, safeName, dest, mime, kind);
        append(record);
        return record;
    }

    public JSONObject saveCodeSnippet(String filename, String content) throws Exception {
        String safeName = sanitizeFilename(filename == null || filename.trim().isEmpty() ? "snippet.txt" : filename.trim());
        byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        String id = UUID.randomUUID().toString();
        File dest = new File(getUploadsDir(), id + "_" + safeName);
        try (FileOutputStream fos = new FileOutputStream(dest)) {
            fos.write(bytes);
        }
        JSONObject record = inspectFileRecord(id, safeName, dest, "text/plain", "code");
        append(record);
        return record;
    }

    public JSONObject addWebsiteUrl(String rawUrl, String label) throws Exception {
        String url = rawUrl == null ? "" : rawUrl.trim();
        if (url.isEmpty()) throw new IllegalArgumentException("URL is empty");
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://" + url;
        }
        URL parsed = new URL(url);
        String proto = parsed.getProtocol().toLowerCase(Locale.ROOT);
        if (!"http".equals(proto) && !"https".equals(proto)) {
            throw new IllegalArgumentException("Only http:// and https:// URLs are allowed");
        }
        if (parsed.getHost() == null || parsed.getHost().isEmpty()) {
            throw new IllegalArgumentException("Invalid URL host");
        }
        String id = UUID.randomUUID().toString();
        JSONObject record = new JSONObject();
        record.put("id", id);
        record.put("kind", "url");
        record.put("name", (label == null || label.trim().isEmpty()) ? parsed.getHost() : label.trim());
        record.put("url", url);
        record.put("host", parsed.getHost());
        record.put("mimeType", "text/uri-list");
        record.put("size", 0);
        record.put("createdAt", System.currentTimeMillis());
        append(record);
        return record;
    }

    public synchronized void updateField(String id, String key, Object value) {
        try {
            JSONArray arr = loadArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj != null && id != null && id.equals(obj.optString("id"))) {
                    obj.put(key, value);
                }
            }
            saveArray(arr);
        } catch (Exception ignored) {}
    }

    public synchronized void deleteById(String id) {
        JSONArray arr = loadArray();
        JSONArray next = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            if (id != null && id.equals(item.optString("id"))) {
                String lp = item.optString("localPath", "");
                if (!lp.isEmpty()) {
                    File f = new File(lp);
                    if (f.exists()) f.delete();
                }
                continue;
            }
            next.put(item);
        }
        saveArray(next);
    }

    private JSONObject inspectFileRecord(String id, String name, File file, String mimeType, String kind) throws Exception {
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        MessageDigest md5 = MessageDigest.getInstance("MD5");

        try (InputStream fis = new BufferedInputStream(new FileInputStream(file));
             DigestInputStream dis = new DigestInputStream(fis, sha256)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = dis.read(buf)) != -1) {
                sha1.update(buf, 0, n);
                md5.update(buf, 0, n);
            }
        }

        JSONObject record = new JSONObject();
        record.put("id", id);
        record.put("kind", kind);
        record.put("name", name);
        record.put("localPath", file.getAbsolutePath());
        record.put("mimeType", mimeType);
        record.put("size", file.length());
        record.put("sha256", toHex(sha256.digest()));
        record.put("sha1", toHex(sha1.digest()));
        record.put("md5", toHex(md5.digest()));
        record.put("createdAt", System.currentTimeMillis());

        if ("apk".equals(kind) || "archive".equals(kind)) {
            record.put("archive", inspectZip(file));
        }
        if ("code".equals(kind) || isLikelyText(name, mimeType)) {
            record.put("preview", readTextPreview(file));
        }
        return record;
    }

    private JSONObject inspectZip(File file) {
        JSONObject info = new JSONObject();
        int entryCount = 0;
        long totalUncompressed = 0;
        boolean hasManifest = false;
        boolean hasResources = false;
        int dexCount = 0;
        int sigFileCount = 0;
        int soCount = 0;
        Set<String> abis = new TreeSet<>();
        JSONArray entries = new JSONArray();

        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String ename = entry.getName();
                entryCount++;
                if (entry.getSize() > 0) totalUncompressed += entry.getSize();
                if ("AndroidManifest.xml".equals(ename)) hasManifest = true;
                else if ("resources.arsc".equals(ename)) hasResources = true;
                else if (ename.matches("^classes\\d*\\.dex$")) dexCount++;
                else if (ename.startsWith("META-INF/") && (ename.endsWith(".RSA") || ename.endsWith(".DSA") || ename.endsWith(".EC") || ename.endsWith(".SF"))) sigFileCount++;
                else if (ename.startsWith("lib/") && ename.endsWith(".so")) {
                    soCount++;
                    String[] parts = ename.split("/");
                    if (parts.length >= 3) abis.add(parts[1]);
                }
                if (entries.length() < MAX_ZIP_ENTRIES_LISTED) {
                    JSONObject eObj = new JSONObject();
                    eObj.put("name", ename);
                    eObj.put("size", entry.getSize());
                    eObj.put("dir", entry.isDirectory());
                    entries.put(eObj);
                }
                zis.closeEntry();
            }
            info.put("valid", true);
            info.put("entryCount", entryCount);
            info.put("totalUncompressed", totalUncompressed);
            info.put("hasManifest", hasManifest);
            info.put("hasResources", hasResources);
            info.put("dexCount", dexCount);
            info.put("signatureFiles", sigFileCount);
            info.put("nativeLibCount", soCount);
            info.put("abis", new JSONArray(abis));
            info.put("entries", entries);
            info.put("truncated", entryCount > MAX_ZIP_ENTRIES_LISTED);
        } catch (Exception e) {
            try { info.put("valid", false).put("error", e.getMessage()); } catch (Exception ignored) {}
        }
        return info;
    }

    private JSONObject readTextPreview(File file) {
        JSONObject p = new JSONObject();
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int rem = MAX_PREVIEW_BYTES;
            int n;
            while (rem > 0 && (n = in.read(buf, 0, Math.min(buf.length, rem))) != -1) {
                out.write(buf, 0, n);
                rem -= n;
            }
            String text = out.toString("UTF-8");
            p.put("text", text);
            p.put("linesShown", text.isEmpty() ? 0 : text.split("\n", -1).length);
            p.put("truncated", file.length() > MAX_PREVIEW_BYTES);
        } catch (Exception e) {
            try { p.put("error", e.getMessage()); } catch (Exception ignored) {}
        }
        return p;
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.trim().isEmpty()) return name.trim();
            }
        } catch (Exception ignored) {}
        String last = uri.getLastPathSegment();
        return (last == null || last.isEmpty()) ? "upload.bin" : last;
    }

    private static String classifyKind(String name, String mime) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".apk") || lower.endsWith(".aab") || lower.endsWith(".xapk") || lower.endsWith(".apks") || lower.endsWith(".dex")) return "apk";
        if (lower.endsWith(".zip") || lower.endsWith(".jar") || lower.endsWith(".tar") || lower.endsWith(".gz") || lower.endsWith(".tgz") || lower.endsWith(".7z") || lower.endsWith(".rar") || lower.endsWith(".whl") || lower.endsWith(".vsix") || lower.endsWith(".nupkg")) return "archive";
        if (isLikelyText(name, mime)) return "code";
        return "file";
    }

    private static boolean isLikelyText(String name, String mime) {
        if (mime != null && (mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") || mime.contains("javascript"))) return true;
        String lower = name.toLowerCase(Locale.ROOT);
        String[] exts = {
                ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx", ".py", ".java", ".kt", ".kts",
                ".c", ".h", ".cpp", ".cc", ".hpp", ".rs", ".go", ".sh", ".bash", ".json",
                ".xml", ".yaml", ".yml", ".toml", ".ini", ".cfg", ".conf", ".md", ".txt",
                ".html", ".css", ".sql", ".smali", ".gradle", ".properties", ".csv", ".log", ".proto"
        };
        for (String ext : exts) if (lower.endsWith(ext)) return true;
        return false;
    }

    private static String sanitizeFilename(String name) {
        String base = name.replace('\\', '/');
        int idx = base.lastIndexOf('/');
        if (idx >= 0) base = base.substring(idx + 1);
        base = base.replaceAll("[^A-Za-z0-9._-]", "_");
        if (base.isEmpty() || ".".equals(base) || "..".equals(base)) return "upload.bin";
        return base.length() > 120 ? base.substring(base.length() - 120) : base;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        return sb.toString();
    }

    private JSONArray loadArray() {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return new JSONArray(prefs.getString(TARGETS_KEY, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private void saveArray(JSONArray arr) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString(TARGETS_KEY, arr.toString()).apply();
    }

    private synchronized void append(JSONObject record) {
        JSONArray current = loadArray();
        JSONArray next = new JSONArray();
        next.put(record);
        for (int i = 0; i < current.length() && next.length() < 50; i++) next.put(current.opt(i));
        saveArray(next);
    }
}
