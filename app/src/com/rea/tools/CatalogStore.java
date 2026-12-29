package com.rea.tools;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Loads the embedded rea-agents v7.2.0 tool catalog (288 tools, 19 families, 6 prompts)
 * and imported rea-chatgpt-plugin-7.2.1 docs (24 files) directly from APK assets.
 */
public class CatalogStore {
    public static final class Family {
        public final String id;
        public final int count;
        public final long bytesOff;
        public final long bytesCompactEst;

        public Family(String id, int count, long bytesOff, long bytesCompactEst) {
            this.id = id;
            this.count = count;
            this.bytesOff = bytesOff;
            this.bytesCompactEst = bytesCompactEst;
        }
    }

    public static final class Tool {
        public final String name;
        public final String description;
        public final List<String> families;
        public final String inputSchemaJson;
        public final boolean readOnly;
        public final boolean hot;
        public final long bytesOff;
        public final long bytesCompact;

        public Tool(String name, String description, List<String> families,
                    String inputSchemaJson, boolean readOnly, boolean hot,
                    long bytesOff, long bytesCompact) {
            this.name = name;
            this.description = description;
            this.families = families;
            this.inputSchemaJson = inputSchemaJson;
            this.readOnly = readOnly;
            this.hot = hot;
            this.bytesOff = bytesOff;
            this.bytesCompact = bytesCompact;
        }
    }

    public static final class Prompt {
        public final String name;
        public final String description;
        public final List<String> args;

        public Prompt(String name, String description, List<String> args) {
            this.name = name;
            this.description = description;
            this.args = args;
        }
    }

    public static final class PluginDoc {
        public final String name;
        public final String path;
        public final long size;
        public final String content;
        public final boolean truncated;

        public PluginDoc(String name, String path, long size, String content, boolean truncated) {
            this.name = name;
            this.path = path;
            this.size = size;
            this.content = content;
            this.truncated = truncated;
        }
    }

    public static final class CliCommand {
        public final String name;
        public final String description;

        public CliCommand(String name, String description) {
            this.name = name;
            this.description = description;
        }
    }

    public String version = "7.2.0";
    public String upstreamUrl = "https://github.com/morluto/rea";
    public int cliCommandCount = 231;
    public int mcpToolCount = 288;
    public int mcpPromptCount = 6;
    public long allBytesOff = 477851;
    public long allBytesCompact = 914888;
    public final Set<String> hotTools = new HashSet<>();
    public final List<Family> families = new ArrayList<>();
    public final List<Tool> tools = new ArrayList<>();
    public final List<CliCommand> cliCommands = new ArrayList<>();
    public final List<Prompt> prompts = new ArrayList<>();
    public final List<PluginDoc> pluginDocs = new ArrayList<>();

    public void loadFromAssets(Context ctx) throws Exception {
        String rawCat = readAsset(ctx, "catalog.json");
        JSONObject root = new JSONObject(rawCat);
        version = root.optString("version", "7.2.0");
        cliCommandCount = root.optInt("cli_command_count", 231);
        mcpToolCount = root.optInt("mcp_tool_count", 288);
        mcpPromptCount = root.optInt("mcp_prompt_count", 6);
        allBytesOff = root.optLong("all_tools_list_bytes_off", 477851);
        allBytesCompact = root.optLong("all_tools_list_bytes_compact", 914888);

        JSONArray hotArr = root.optJSONArray("hot_tools");
        hotTools.clear();
        if (hotArr != null) {
            for (int i = 0; i < hotArr.length(); i++) hotTools.add(hotArr.optString(i));
        }

        families.clear();
        JSONArray fArr = root.optJSONArray("families");
        if (fArr != null) {
            for (int i = 0; i < fArr.length(); i++) {
                JSONObject f = fArr.getJSONObject(i);
                families.add(new Family(
                        f.optString("id"),
                        f.optInt("count"),
                        f.optLong("bytes_off"),
                        f.optLong("bytes_compact_est", f.optLong("bytes_off"))
                ));
            }
        }

        tools.clear();
        JSONArray tArr = root.optJSONArray("tools");
        if (tArr != null) {
            for (int i = 0; i < tArr.length(); i++) {
                JSONObject t = tArr.getJSONObject(i);
                List<String> fams = new ArrayList<>();
                JSONArray tf = t.optJSONArray("families");
                if (tf != null) {
                    for (int j = 0; j < tf.length(); j++) fams.add(tf.optString(j));
                }
                JSONObject ann = t.optJSONObject("annotations");
                boolean ro = ann != null && ann.optBoolean("readOnlyHint", false);
                String name = t.optString("name");
                JSONObject schema = t.optJSONObject("inputSchema");
                String schemaText = schema == null ? "{}" : schema.toString(2);
                tools.add(new Tool(
                        name,
                        t.optString("description"),
                        fams,
                        schemaText,
                        ro,
                        hotTools.contains(name),
                        t.optLong("bytes_off"),
                        t.optLong("bytes_compact", t.optLong("bytes_off"))
                ));
            }
        }

        prompts.clear();
        JSONArray pArr = root.optJSONArray("prompts");
        if (pArr != null) {
            for (int i = 0; i < pArr.length(); i++) {
                JSONObject p = pArr.getJSONObject(i);
                List<String> args = new ArrayList<>();
                JSONArray aArr = p.optJSONArray("arguments");
                if (aArr != null) {
                    for (int j = 0; j < aArr.length(); j++) {
                        JSONObject a = aArr.getJSONObject(j);
                        args.add(a.optString("name") + (a.optBoolean("required") ? " *" : ""));
                    }
                }
                prompts.add(new Prompt(p.optString("name"), p.optString("description"), args));
            }
        }

        pluginDocs.clear();
        try {
            String rawPlugin = readAsset(ctx, "plugin-data.js");
            int eq = rawPlugin.indexOf('=');
            if (eq >= 0) {
                String jsonPart = rawPlugin.substring(eq + 1).trim();
                if (jsonPart.endsWith(";")) jsonPart = jsonPart.substring(0, jsonPart.length() - 1);
                JSONArray docs = new JSONArray(jsonPart);
                for (int i = 0; i < docs.length(); i++) {
                    JSONObject d = docs.getJSONObject(i);
                    pluginDocs.add(new PluginDoc(
                            d.optString("name"),
                            d.optString("path"),
                            d.optLong("size"),
                            d.optString("content"),
                            d.optBoolean("truncated", false)
                    ));
                }
            }
        } catch (Exception ignored) {}

        cliCommands.clear();
        try {
            String rawCli = readAsset(ctx, "cli-commands.json");
            JSONObject cliRoot = new JSONObject(rawCli);
            upstreamUrl = cliRoot.optString("upstream", upstreamUrl);
            JSONArray cArr = cliRoot.optJSONArray("commands");
            if (cArr != null) {
                for (int i = 0; i < cArr.length(); i++) {
                    JSONObject c = cArr.getJSONObject(i);
                    cliCommands.add(new CliCommand(c.optString("name"), c.optString("description")));
                }
            }
            if (!cliCommands.isEmpty()) cliCommandCount = cliCommands.size();
        } catch (Exception ignored) {}
    }

    public Tool findTool(String name) {
        for (Tool t : tools) {
            if (t.name.equals(name)) return t;
        }
        return null;
    }

    private static String readAsset(Context ctx, String name) throws Exception {
        try (InputStream is = ctx.getAssets().open(name);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }
}
