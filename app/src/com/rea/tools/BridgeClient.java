package com.rea.tools;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Pure Java HTTP client for the embedded (127.0.0.1) REA MCP bridge.
 */
public final class BridgeClient {
    private BridgeClient() {}

    public static JSONObject getJson(String baseUrl, String path, int timeoutMs) throws Exception {
        HttpURLConnection conn = open(baseUrl + path, "GET", timeoutMs);
        return readJsonResponse(conn);
    }

    public static JSONObject postJson(String baseUrl, String path, JSONObject body, int timeoutMs) throws Exception {
        HttpURLConnection conn = open(baseUrl + path, "POST", timeoutMs);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        byte[] payload = (body == null ? "{}" : body.toString()).getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(payload.length);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(payload);
            out.flush();
        }
        return readJsonResponse(conn);
    }

    public static JSONObject runCli(String baseUrl, List<String> args) throws Exception {
        JSONArray arr = new JSONArray();
        for (String a : args) arr.put(a);
        return postJson(baseUrl, "/cli/run", new JSONObject().put("args", arr), 90000);
    }

    public static JSONObject callTool(String baseUrl, String name, JSONObject args) throws Exception {
        JSONObject req = new JSONObject().put("name", name).put("arguments", args == null ? new JSONObject() : args);
        return postJson(baseUrl, "/tools/call", req, 65000);
    }

    public static JSONObject restartSession(String baseUrl, List<String> families,
                                            String outputProfile, String catalogProfile) throws Exception {
        JSONArray arr = new JSONArray();
        for (String f : families) arr.put(f);
        JSONObject req = new JSONObject()
                .put("families", arr)
                .put("outputSchemaProfile", outputProfile)
                .put("toolCatalogProfile", catalogProfile);
        return postJson(baseUrl, "/session/restart", req, 60000);
    }

    public static JSONObject inspectUrl(String baseUrl, String url) throws Exception {
        return postJson(baseUrl, "/url/inspect", new JSONObject().put("url", url), 15000);
    }

    public static JSONObject uploadFileRaw(String baseUrl, File file, String displayName, String mimeType) throws Exception {
        URL u = new URL(baseUrl);
        String host = u.getHost();
        if (!"127.0.0.1".equals(host) && !"localhost".equals(host)) {
            throw new IllegalArgumentException("Upload restricted to 127.0.0.1 or localhost");
        }
        String encoded = URLEncoder.encode(displayName, "UTF-8").replace("+", "%20");
        HttpURLConnection conn = open(baseUrl + "/upload/raw", "POST", 60000);
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(file.length());
        conn.setRequestProperty("Content-Type", "application/octet-stream");
        conn.setRequestProperty("X-Filename", encoded);
        conn.setRequestProperty("X-Mime-Type", mimeType == null ? "application/octet-stream" : mimeType);
        try (InputStream in = new BufferedInputStream(new FileInputStream(file));
             OutputStream out = conn.getOutputStream()) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.flush();
        }
        return readJsonResponse(conn);
    }

    private static HttpURLConnection open(String fullUrl, String method, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(fullUrl).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(timeoutMs);
        return conn;
    }

    private static JSONObject readJsonResponse(HttpURLConnection conn) throws Exception {
        int status = conn.getResponseCode();
        InputStream is = status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (is != null) {
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = is.read(buf)) != -1 && total < 1024 * 1024) {
                out.write(buf, 0, n);
                total += n;
            }
            is.close();
        }
        conn.disconnect();
        String text = out.toString("UTF-8");
        JSONObject obj = text.trim().isEmpty() ? new JSONObject() : new JSONObject(text);
        if (status >= 400 && !obj.has("ok")) {
            obj.put("ok", false);
            obj.put("error", obj.optString("error", "HTTP " + status));
        }
        return obj;
    }
}
