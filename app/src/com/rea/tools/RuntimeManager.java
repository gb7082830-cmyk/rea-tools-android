package com.rea.tools;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Native Android runtime supervisor:
 * - Executes libnode_bin.so directly from ApplicationInfo.nativeLibraryDir
 *   (Android-native SELinux W^X compliant, targetSdkVersion 31+, ZERO Termux!).
 * - Extracts pure-JS rea-agents v7.2.0 + rea-bridge.mjs + rea-chatgpt-plugin-7.2.1
 *   and TLS CA bundle (cert.pem) once into app-private files/.
 */
public class RuntimeManager {
    public interface Listener {
        void onStatus(String state, String message, int progress, String url);
    }

    private static final String ASSET_TAR = "rea-runtime.tar.gz";
    private static final String ASSET_CERT = "cert.pem";
    private static final String RUNTIME_VERSION = "7.2.0-native-r4";
    private static final String PREFS_NAME = "rea_tools_prefs";
    private static final int MAX_LOG_LINES = 150;

    private final Context context;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final File runtimeDir;
    private final File markerFile;
    private final File certFile;
    private final Deque<String> logLines = new ArrayDeque<>();

    private volatile Process bridgeProcess;
    private volatile String statusState = "idle";
    private volatile String statusMessage = "Initializing...";
    private volatile String bridgeUrl = null;
    private volatile int progressPct = 0;

    public RuntimeManager(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.runtimeDir = new File(this.context.getFilesDir(), "runtime");
        this.markerFile = new File(runtimeDir, ".installed_version");
        this.certFile = new File(runtimeDir, "etc/tls/cert.pem");
    }

    public String getState() { return statusState; }
    public String getMessage() { return statusMessage; }
    public int getProgress() { return progressPct; }
    public String getBridgeUrl() { return bridgeUrl; }

    public synchronized String getLogs() {
        StringBuilder sb = new StringBuilder();
        for (String line : logLines) sb.append(line).append('\n');
        return sb.toString();
    }

    public boolean isInstalled() {
        try {
            if (!markerFile.exists() || !certFile.exists()) return false;
            File reaMjs = new File(runtimeDir, "usr/lib/node_modules/rea-agents/scripts/rea.mjs");
            if (!reaMjs.exists()) return false;
            return RUNTIME_VERSION.equals(readSmallText(markerFile).trim());
        } catch (Exception e) {
            return false;
        }
    }

    public synchronized void startAsync(boolean forceReinstall) {
        if ("extracting".equals(statusState) || "starting".equals(statusState)) return;
        if ("running".equals(statusState) && !forceReinstall && bridgeProcess != null && bridgeProcess.isAlive()) {
            emit();
            return;
        }
        new Thread(() -> {
            try {
                stopBridge();
                if (forceReinstall || !isInstalled()) {
                    extractRuntime();
                }
                launchBridge();
            } catch (Exception e) {
                appendLog("ERROR: " + e.getMessage());
                setStatus("error", "Runtime error: " + e.getMessage(), progressPct, null);
            }
        }, "rea-native-supervisor").start();
    }

    public synchronized void stopBridge() {
        Process p = bridgeProcess;
        bridgeProcess = null;
        bridgeUrl = null;
        if (p != null) {
            try { p.destroy(); } catch (Exception ignored) {}
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && p.isAlive()) p.destroyForcibly();
            } catch (Exception ignored) {}
        }
        if (!"extracting".equals(statusState) && !"error".equals(statusState)) {
            setStatus("stopped", "Runtime stopped", isInstalled() ? 100 : 0, null);
        }
    }

    private void extractRuntime() throws IOException {
        setStatus("extracting", "Extracting REA runtime (first launch)...", 2, null);
        appendLog("Extracting " + ASSET_TAR + " into " + runtimeDir.getAbsolutePath());
        if (runtimeDir.exists()) deleteRecursive(runtimeDir);
        if (!runtimeDir.mkdirs()) throw new IOException("Could not create " + runtimeDir);

        AssetManager am = context.getAssets();

        // 1. Copy TLS CA bundle for offline HTTPS inside isolated Node.js
        File certParent = certFile.getParentFile();
        if (certParent != null) certParent.mkdirs();
        try (InputStream cis = am.open(ASSET_CERT); OutputStream cos = new FileOutputStream(certFile)) {
            byte[] cbuf = new byte[16 * 1024];
            int n;
            while ((n = cis.read(cbuf)) != -1) cos.write(cbuf, 0, n);
        }

        // 2. Extract pure-JS rea-agents v7.2.0 + bridge + plugin docs
        byte[] buf = new byte[64 * 1024];
        int filesExtracted = 0;
        String pendingLongName = null;
        String canonicalRoot = runtimeDir.getCanonicalPath() + File.separator;

        try (InputStream raw = new BufferedInputStream(am.open(ASSET_TAR), 64 * 1024);
             GZIPInputStream gis = new GZIPInputStream(raw, 64 * 1024)) {
            byte[] header = new byte[512];
            while (readFully(gis, header, 0, 512) == 512) {
                if (isAllZero(header)) break;
                String name = pendingLongName != null ? pendingLongName : parseTarString(header, 0, 100);
                pendingLongName = null;
                long size = parseOctal(header, 124, 12);
                byte typeFlag = header[156];

                if (typeFlag == 'L') {
                    byte[] nameBytes = new byte[(int) size];
                    readFully(gis, nameBytes, 0, (int) size);
                    skipPadding(gis, size);
                    int nul = nameBytes.length;
                    for (int i = 0; i < nameBytes.length; i++) if (nameBytes[i] == 0) { nul = i; break; }
                    pendingLongName = new String(nameBytes, 0, nul, StandardCharsets.UTF_8);
                    continue;
                }
                if (typeFlag == 'x' || typeFlag == 'g') {
                    skipBytes(gis, size);
                    skipPadding(gis, size);
                    continue;
                }

                File out = new File(runtimeDir, name);
                String canonicalOut = out.getCanonicalPath();
                if (!canonicalOut.startsWith(canonicalRoot) && !canonicalOut.equals(runtimeDir.getCanonicalPath())) {
                    skipBytes(gis, size);
                    skipPadding(gis, size);
                    continue;
                }

                if (typeFlag == '5') {
                    out.mkdirs();
                } else if (typeFlag == '0' || typeFlag == 0) {
                    File parent = out.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        long rem = size;
                        while (rem > 0) {
                            int n = gis.read(buf, 0, (int) Math.min(buf.length, rem));
                            if (n < 0) throw new IOException("EOF extracting " + name);
                            fos.write(buf, 0, n);
                            rem -= n;
                        }
                    }
                    filesExtracted++;
                    if (filesExtracted % 250 == 0) {
                        int pct = Math.min(95, 4 + (filesExtracted * 90 / 12200));
                        setStatus("extracting", "Imported " + filesExtracted + " / ~12,137 files...", pct, null);
                    }
                } else {
                    skipBytes(gis, size);
                }
                skipPadding(gis, size);
            }
        }

        writeSmallText(markerFile, RUNTIME_VERSION + "\n");
        appendLog("Extraction finished: " + filesExtracted + " files");
        setStatus("extracting", "Ready (" + filesExtracted + " files)", 100, null);
    }

    private void launchBridge() throws IOException {
        setStatus("starting", "Starting native libnode_bin.so + rea mcp...", 100, null);

        String nativeLibDir = context.getApplicationInfo().nativeLibraryDir;
        File nodeBin = new File(nativeLibDir, "libnode_bin.so");
        if (!nodeBin.exists()) {
            throw new IOException("Native Node binary not found at " + nodeBin.getAbsolutePath());
        }

        File bridgeScript = new File(runtimeDir, "usr/share/rea-bridge/rea-bridge.mjs");
        File reaMjs = new File(runtimeDir, "usr/lib/node_modules/rea-agents/scripts/rea.mjs");
        File homeDir = new File(context.getFilesDir(), "home");
        File tmpDir = new File(context.getCacheDir(), "rea-tmp");
        File uploadsDir = new File(context.getFilesDir(), "uploads");
        homeDir.mkdirs();
        tmpDir.mkdirs();
        uploadsDir.mkdirs();

        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String families = prefs.getString("families", "session,artifact");
        String outputProfile = prefs.getString("outputProfile", "off");
        String catalogProfile = prefs.getString("catalogProfile", "full");

        ProcessBuilder pb = new ProcessBuilder(nodeBin.getAbsolutePath(), bridgeScript.getAbsolutePath());
        pb.directory(homeDir);
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("HOME", homeDir.getAbsolutePath());
        env.put("PREFIX", new File(runtimeDir, "usr").getAbsolutePath());
        env.put("TMPDIR", tmpDir.getAbsolutePath());
        env.put("LD_LIBRARY_PATH", nativeLibDir);
        env.put("SSL_CERT_FILE", certFile.getAbsolutePath());
        env.put("NODE_EXTRA_CA_CERTS", certFile.getAbsolutePath());
        env.put("PATH", nativeLibDir + ":/system/bin");
        env.put("REA_NODE_BIN", nodeBin.getAbsolutePath());
        env.put("REA_BIN", reaMjs.getAbsolutePath());
        env.put("REA_UPLOADS_DIR", uploadsDir.getAbsolutePath());
        env.put("REA_BRIDGE_PORT", "0");
        env.put("REA_DEFAULT_FAMILIES", families);
        env.put("REA_DEFAULT_OUTPUT_PROFILE", outputProfile);
        env.put("REA_DEFAULT_CATALOG_PROFILE", catalogProfile);

        final Process proc = pb.start();
        bridgeProcess = proc;
        appendLog("Started " + nodeBin.getAbsolutePath() + " (families=" + (families.isEmpty() ? "all" : families) + ", output=" + outputProfile + ")");

        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    appendLog(line);
                    if (line.startsWith("REA_BRIDGE_URL=")) {
                        String url = line.substring("REA_BRIDGE_URL=".length()).trim();
                        if (bridgeProcess == proc) {
                            setStatus("running", "Native REA runtime live (no Termux)", 100, url);
                        }
                    }
                }
            } catch (IOException ignored) {}
            int code = -1;
            try { code = proc.waitFor(); } catch (InterruptedException ignored) {}
            if (bridgeProcess == proc) {
                bridgeProcess = null;
                bridgeUrl = null;
                if (code != 0) setStatus("error", "Native runtime exited with code " + code, 100, null);
                else setStatus("stopped", "Runtime stopped", 100, null);
            }
        }, "rea-node-stdout");
        reader.setDaemon(true);
        reader.start();
    }

    private synchronized void setStatus(String state, String message, int pct, String url) {
        this.statusState = state;
        this.statusMessage = message;
        this.progressPct = pct;
        if (url != null || "stopped".equals(state) || "error".equals(state)) this.bridgeUrl = url;
        emit();
    }

    private void emit() {
        final String st = statusState;
        final String msg = statusMessage;
        final int pct = progressPct;
        final String url = bridgeUrl;
        mainHandler.post(() -> {
            if (listener != null) listener.onStatus(st, msg, pct, url);
        });
    }

    private synchronized void appendLog(String line) {
        if (logLines.size() >= MAX_LOG_LINES) logLines.removeFirst();
        logLines.addLast(line);
    }

    private static int readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int n = in.read(buf, off + total, len - total);
            if (n < 0) return total == 0 ? -1 : total;
            total += n;
        }
        return total;
    }

    private static void skipBytes(InputStream in, long count) throws IOException {
        byte[] tmp = new byte[8192];
        long rem = count;
        while (rem > 0) {
            int n = in.read(tmp, 0, (int) Math.min(tmp.length, rem));
            if (n < 0) return;
            rem -= n;
        }
    }

    private static void skipPadding(InputStream in, long size) throws IOException {
        long rem = size % 512;
        if (rem != 0) skipBytes(in, 512 - rem);
    }

    private static boolean isAllZero(byte[] buf) {
        for (byte b : buf) if (b != 0) return false;
        return true;
    }

    private static String parseTarString(byte[] buf, int off, int len) {
        int end = off;
        while (end < off + len && buf[end] != 0) end++;
        return new String(buf, off, end - off, StandardCharsets.UTF_8);
    }

    private static long parseOctal(byte[] buf, int off, int len) {
        long val = 0;
        int i = off, end = off + len;
        while (i < end && (buf[i] == 0 || buf[i] == ' ')) i++;
        while (i < end && buf[i] >= '0' && buf[i] <= '7') {
            val = (val << 3) | (buf[i] - '0');
            i++;
        }
        return val;
    }

    private static String readSmallText(File f) throws IOException {
        byte[] data = new byte[(int) Math.min(4096, f.length())];
        try (FileInputStream fis = new FileInputStream(f)) {
            int n = fis.read(data);
            return n <= 0 ? "" : new String(data, 0, n, StandardCharsets.UTF_8);
        }
    }

    private static void writeSmallText(File f, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }
}
