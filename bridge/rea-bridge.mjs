#!/usr/bin/env node
/**
 * Localhost HTTP <-> stdio MCP bridge for the REA Tools Android APK.
 *
 * Binds strictly to 127.0.0.1 (default port 8787) and spawns the installed
 * `rea mcp` server directly over stdio (avoiding the doctor's Android
 * `sweepTokenOwnedProcesses` / `baseline_unavailable` gate).
 */
import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { spawn } from "node:child_process";

const HOST = "127.0.0.1";
const PORT = process.env.REA_BRIDGE_PORT !== undefined ? Number(process.env.REA_BRIDGE_PORT) : 8787;
const HOME = process.env.HOME || "/data/user/0/com.agy/files";
const PREFIX = process.env.PREFIX || path.join(HOME, "usr");
const NODE_BIN = process.env.REA_NODE_BIN || process.execPath;
const REA_BIN = process.env.REA_BIN || path.join(PREFIX, "bin", "rea");
const ANTIGRAVITY_CONFIG = path.join(HOME, ".gemini", "config", "mcp_config.json");
const CODEX_CONFIG = path.join(HOME, ".codex", "config.toml");
const UPLOADS_DIR = process.env.REA_UPLOADS_DIR || path.join(HOME, ".cache", "rea-uploads");
const MAX_UPLOAD_BYTES = 150 * 1024 * 1024;
const MAX_CLI_OUTPUT_BYTES = 512 * 1024;

const OUTPUT_SCHEMA_PROFILES = ["off", "compact"];
const OUTPUT_SCHEMA_CONSTRAINT =
  'REA_MCP_OUTPUT_SCHEMA_PROFILE must be "off" (default) or "compact". The off profile omits output schemas; compact advertises every output schema within a 4,096-byte budget. The "full" output profile was removed: remove the setting or select "compact".';
const TOOL_CATALOG_PROFILES = ["full", "hot-cold"];
const VALID_FAMILIES = [
  "direct",
  "enhanced",
  "native",
  "artifact",
  "managed",
  "firmware",
  "uefi",
  "android",
  "pcap",
  "flutter",
  "frida",
  "apktool",
  "jeb",
  "adb",
  "browser",
  "electron",
  "javascript-runtime",
  "application",
  "session",
];

let child = null;
let rpcId = 1;
const pending = new Map();
let readBuf = "";
let stderrTail = "";
let state = {
  running: false,
  starting: false,
  lastError: null,
  serverInfo: null,
  protocolVersion: null,
  tools: [],
  toolsListBytes: 0,
  prompts: [],
  startupMs: null,
  pid: null,
  config: {
    families: ["session", "artifact"],
    outputSchemaProfile: "off",
    toolCatalogProfile: "full",
  },
};

function readCurrentAntigravityConfig() {
  try {
    const raw = fs.readFileSync(ANTIGRAVITY_CONFIG, "utf8");
    const parsed = JSON.parse(raw);
    const env = parsed?.mcpServers?.rea?.env || {};
    const families = env.REA_MCP_TOOL_FAMILIES
      ? env.REA_MCP_TOOL_FAMILIES.split(",").map((s) => s.trim()).filter(Boolean)
      : [];
    return {
      ok: true,
      path: ANTIGRAVITY_CONFIG,
      config: parsed,
      summary: {
        families,
        outputSchemaProfile: env.REA_MCP_OUTPUT_SCHEMA_PROFILE || "off",
        toolCatalogProfile: env.REA_MCP_TOOL_CATALOG_PROFILE || "full",
        timeoutSeconds: parsed?.mcpServers?.rea?.timeoutSeconds ?? 450,
      },
    };
  } catch (err) {
    return { ok: false, path: ANTIGRAVITY_CONFIG, error: String(err.message || err) };
  }
}

function readCurrentCodexConfig() {
  try {
    const raw = fs.readFileSync(CODEX_CONFIG, "utf8");
    return { ok: true, path: CODEX_CONFIG, raw };
  } catch (err) {
    return { ok: false, path: CODEX_CONFIG, error: String(err.message || err) };
  }
}

function rejectAllPending(reason) {
  for (const [, p] of pending) {
    clearTimeout(p.timer);
    p.reject(new Error(reason));
  }
  pending.clear();
}

function stopChild() {
  if (child) {
    const old = child;
    child = null;
    rejectAllPending("MCP session restarted");
    try { old.kill("SIGTERM"); } catch {}
  }
  state.running = false;
  state.pid = null;
  readBuf = "";
}

function sendRpc(method, params = {}, timeoutMs = 45000) {
  if (!child || !child.stdin.writable) {
    return Promise.reject(new Error("REA MCP server is not running"));
  }
  const id = rpcId++;
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      pending.delete(id);
      reject(new Error(`RPC ${method} timed out after ${timeoutMs}ms`));
    }, timeoutMs);
    pending.set(id, { resolve, reject, timer });
    child.stdin.write(JSON.stringify({ jsonrpc: "2.0", id, method, params }) + "\n");
  });
}

function sendNotification(method, params = {}) {
  if (!child || !child.stdin.writable) return;
  child.stdin.write(JSON.stringify({ jsonrpc: "2.0", method, params }) + "\n");
}

function validateConfig(input = {}) {
  const outputSchemaProfile = input.outputSchemaProfile ?? "off";
  if (!OUTPUT_SCHEMA_PROFILES.includes(outputSchemaProfile)) {
    throw new Error(OUTPUT_SCHEMA_CONSTRAINT);
  }
  const toolCatalogProfile = input.toolCatalogProfile ?? "full";
  if (!TOOL_CATALOG_PROFILES.includes(toolCatalogProfile)) {
    throw new Error('REA_MCP_TOOL_CATALOG_PROFILE must be "full" or "hot-cold".');
  }
  let families = Array.isArray(input.families)
    ? input.families.map((s) => String(s).trim()).filter(Boolean)
    : [];
  families = [...new Set(families)];
  for (const f of families) {
    if (!VALID_FAMILIES.includes(f)) {
      throw new Error(`Invalid tool family "${f}". Valid: ${VALID_FAMILIES.join(", ")}`);
    }
  }
  return { families, outputSchemaProfile, toolCatalogProfile };
}

async function startSession(nextConfig) {
  const cfg = validateConfig(nextConfig);
  stopChild();
  state.starting = true;
  state.lastError = null;
  state.config = cfg;
  stderrTail = "";
  const t0 = Date.now();

  const env = { ...process.env };
  delete env.REA_MCP_TOOL_FAMILIES;
  delete env.REA_MCP_OUTPUT_SCHEMA_PROFILE;
  delete env.REA_MCP_TOOL_CATALOG_PROFILE;
  if (cfg.families.length > 0) {
    env.REA_MCP_TOOL_FAMILIES = cfg.families.join(",");
  }
  env.REA_MCP_OUTPUT_SCHEMA_PROFILE = cfg.outputSchemaProfile;
  if (cfg.toolCatalogProfile !== "full") {
    env.REA_MCP_TOOL_CATALOG_PROFILE = cfg.toolCatalogProfile;
  }

  child = spawn(NODE_BIN, [REA_BIN, "mcp"], { env, stdio: ["pipe", "pipe", "pipe"] });
  state.pid = child.pid;
  const activeChild = child;

  activeChild.stderr.on("data", (d) => {
    stderrTail = (stderrTail + d.toString("utf8")).slice(-4000);
  });
  activeChild.on("exit", (code, sig) => {
    if (child === activeChild) {
      child = null;
      state.running = false;
      state.starting = false;
      state.pid = null;
      if (code !== 0 && code !== null) {
        state.lastError = `rea mcp exited with code ${code}${sig ? ` (${sig})` : ""}`;
      }
      rejectAllPending(state.lastError || "rea mcp exited");
    }
  });
  activeChild.stdout.on("data", (d) => {
    if (child !== activeChild) return;
    readBuf += d.toString("utf8");
    const lines = readBuf.split("\n");
    readBuf = lines.pop();
    for (const line of lines) {
      if (!line.trim()) continue;
      let msg;
      try { msg = JSON.parse(line); } catch { continue; }
      if (msg.id !== undefined && pending.has(msg.id)) {
        const entry = pending.get(msg.id);
        pending.delete(msg.id);
        clearTimeout(entry.timer);
        if (msg.error) {
          entry.reject(new Error(msg.error.message || JSON.stringify(msg.error)));
        } else {
          entry.resolve({ result: msg.result, rawBytes: Buffer.byteLength(line) });
        }
      }
    }
  });

  try {
    const init = await sendRpc("initialize", {
      protocolVersion: "2024-11-05",
      capabilities: {},
      clientInfo: { name: "rea-tools-apk-bridge", version: "7.2.0" },
    });
    state.serverInfo = init.result?.serverInfo || null;
    state.protocolVersion = init.result?.protocolVersion || null;
    sendNotification("notifications/initialized");

    const toolsResp = await sendRpc("tools/list", {});
    state.tools = toolsResp.result?.tools || [];
    state.toolsListBytes = toolsResp.rawBytes;

    const promptsResp = await sendRpc("prompts/list", {});
    state.prompts = promptsResp.result?.prompts || [];

    state.running = true;
    state.starting = false;
    state.startupMs = Date.now() - t0;
    return getHealthPayload();
  } catch (err) {
    state.lastError = String(err.message || err);
    state.starting = false;
    stopChild();
    throw err;
  }
}

function getHealthPayload() {
  return {
    ok: state.running,
    running: state.running,
    starting: state.starting,
    version: "7.2.0",
    platform: `${process.platform}/${process.arch}`,
    node: process.version,
    pid: state.pid,
    startup_ms: state.startupMs,
    last_error: state.lastError,
    stderr_tail: stderrTail,
    serverInfo: state.serverInfo,
    protocolVersion: state.protocolVersion,
    config: state.config,
    stats: {
      tool_count: state.tools.length,
      tools_list_bytes: state.toolsListBytes,
      prompts_count: state.prompts.length,
      has_binary_session: state.tools.some((t) => t.name === "binary_session"),
    },
  };
}

function setCors(req, res) {
  const origin = req.headers.origin;
  if (
    !origin ||
    origin === "null" ||
    origin.startsWith("http://127.0.0.1") ||
    origin.startsWith("http://localhost")
  ) {
    res.setHeader("Access-Control-Allow-Origin", origin || "*");
  }
  res.setHeader("Access-Control-Allow-Methods", "GET,POST,OPTIONS");
  res.setHeader("Access-Control-Allow-Headers", "Content-Type,X-Filename,X-Mime-Type");
}

function sanitizeUploadName(raw) {
  let decoded = "upload.bin";
  try {
    decoded = decodeURIComponent(String(raw || "upload.bin"));
  } catch {
    decoded = String(raw || "upload.bin");
  }
  const base = path.basename(decoded.replace(/\\/g, "/")).replace(/[^A-Za-z0-9._-]/g, "_");
  if (!base || base === "." || base === "..") return "upload.bin";
  return base.length > 120 ? base.slice(-120) : base;
}

function readJsonBody(req, maxBytes = 256 * 1024) {
  return new Promise((resolve, reject) => {
    let body = "";
    req.on("data", (chunk) => {
      body += chunk.toString("utf8");
      if (body.length > maxBytes) {
        reject(new Error("Request body too large"));
        req.destroy();
      }
    });
    req.on("end", () => {
      if (!body.trim()) return resolve({});
      try { resolve(JSON.parse(body)); } catch { reject(new Error("Invalid JSON body")); }
    });
    req.on("error", reject);
  });
}

function sendJson(res, status, data) {
  res.statusCode = status;
  res.setHeader("Content-Type", "application/json; charset=utf-8");
  res.end(JSON.stringify(data));
}

async function handleRawUpload(req, res) {
  fs.mkdirSync(UPLOADS_DIR, { recursive: true });
  const safeName = sanitizeUploadName(req.headers["x-filename"]);
  const outName = `${Date.now()}_${crypto.randomBytes(4).toString("hex")}_${safeName}`;
  const outPath = path.join(UPLOADS_DIR, outName);
  const hash = crypto.createHash("sha256");
  let size = 0;
  let aborted = false;

  await new Promise((resolve, reject) => {
    const ws = fs.createWriteStream(outPath);
    ws.on("error", reject);
    ws.on("finish", resolve);
    req.on("data", (chunk) => {
      if (aborted) return;
      size += chunk.length;
      if (size > MAX_UPLOAD_BYTES) {
        aborted = true;
        ws.destroy();
        try { fs.unlinkSync(outPath); } catch {}
        reject(new Error("Upload exceeds 150 MB limit"));
        req.destroy();
        return;
      }
      hash.update(chunk);
    });
    req.on("error", (err) => {
      if (!aborted) {
        ws.destroy();
        try { fs.unlinkSync(outPath); } catch {}
        reject(err);
      }
    });
    req.pipe(ws);
  });

  return sendJson(res, 200, {
    ok: true,
    filename: safeName,
    storedName: outName,
    path: outPath,
    size,
    sha256: hash.digest("hex"),
  });
}

async function inspectUrl(rawUrl) {
  let target = String(rawUrl || "").trim();
  if (!target.startsWith("http://") && !target.startsWith("https://")) {
    target = "https://" + target;
  }
  const parsed = new URL(target);
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new Error("Only http:// and https:// URLs are supported");
  }
  const t0 = Date.now();
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), 10000);
  try {
    const resp = await fetch(parsed.toString(), {
      method: "GET",
      redirect: "follow",
      signal: ctrl.signal,
      headers: { "User-Agent": "REA-Tools-Bridge/7.2.0" },
    });
    const contentType = resp.headers.get("content-type") || "";
    const contentLength = resp.headers.get("content-length") || null;
    const serverHeader = resp.headers.get("server") || null;
    let bodySnippet = "";
    let title = null;
    if (contentType.includes("text/") || contentType.includes("json") || contentType.includes("xml") || contentType.includes("javascript")) {
      const reader = resp.body?.getReader();
      if (reader) {
        const chunks = [];
        let readBytes = 0;
        while (readBytes < 65536) {
          const { done, value } = await reader.read();
          if (done) break;
          chunks.push(value);
          readBytes += value.length;
        }
        try { await reader.cancel(); } catch {}
        bodySnippet = Buffer.concat(chunks).toString("utf8").slice(0, 4096);
        const m = /<title[^>]*>([\s\S]*?)<\/title>/i.exec(bodySnippet);
        if (m) title = m[1].replace(/\s+/g, " ").trim().slice(0, 200);
      }
    }
    const headersObj = {};
    for (const [k, v] of resp.headers.entries()) {
      headersObj[k] = v;
    }
    return {
      ok: true,
      url: resp.url,
      status: resp.status,
      statusText: resp.statusText,
      latency_ms: Date.now() - t0,
      contentType,
      contentLength,
      server: serverHeader,
      title,
      headers: headersObj,
      snippet: bodySnippet,
    };
  } finally {
    clearTimeout(timer);
  }
}

function runReaCli(args, timeoutMs = 60000) {
  if (!Array.isArray(args) || args.some((a) => typeof a !== "string")) {
    return Promise.reject(new Error("args must be an array of strings"));
  }
  const t0 = Date.now();
  return new Promise((resolve, reject) => {
    const cli = spawn(NODE_BIN, [REA_BIN, ...args], {
      shell: false,
      env: { ...process.env },
      stdio: ["ignore", "pipe", "pipe"],
    });
    let stdout = "";
    let stderr = "";
    let truncated = false;
    const timer = setTimeout(() => {
      try { cli.kill("SIGKILL"); } catch {}
      reject(new Error(`rea CLI timed out after ${timeoutMs}ms`));
    }, timeoutMs);
    const append = (which, chunk) => {
      const s = chunk.toString("utf8");
      if (which === "out") {
        if (stdout.length < MAX_CLI_OUTPUT_BYTES) stdout += s.slice(0, MAX_CLI_OUTPUT_BYTES - stdout.length);
        else truncated = true;
      } else {
        if (stderr.length < MAX_CLI_OUTPUT_BYTES) stderr += s.slice(0, MAX_CLI_OUTPUT_BYTES - stderr.length);
        else truncated = true;
      }
    };
    cli.stdout.on("data", (d) => append("out", d));
    cli.stderr.on("data", (d) => append("err", d));
    cli.on("error", (err) => { clearTimeout(timer); reject(err); });
    cli.on("exit", (code, signal) => {
      clearTimeout(timer);
      resolve({
        ok: code === 0,
        exitCode: code,
        signal: signal || null,
        latency_ms: Date.now() - t0,
        stdout,
        stderr,
        truncated,
      });
    });
  });
}

const server = http.createServer(async (req, res) => {
  setCors(req, res);
  if (req.method === "OPTIONS") {
    res.statusCode = 204;
    return res.end();
  }
  const urlPath = (req.url || "/").split("?")[0];

  try {
    if (req.method === "GET" && urlPath === "/health") {
      return sendJson(res, 200, getHealthPayload());
    }
    if (req.method === "POST" && urlPath === "/cli/run") {
      const body = await readJsonBody(req);
      const out = await runReaCli(body.args || ["--version"], Math.min(120000, Math.max(5000, Number(body.timeoutMs || 60000))));
      return sendJson(res, 200, out);
    }
    if (req.method === "POST" && urlPath === "/upload/raw") {
      return await handleRawUpload(req, res);
    }
    if (req.method === "GET" && urlPath === "/uploads") {
      fs.mkdirSync(UPLOADS_DIR, { recursive: true });
      const items = fs.readdirSync(UPLOADS_DIR).map((name) => {
        const full = path.join(UPLOADS_DIR, name);
        const st = fs.statSync(full);
        return { name, path: full, size: st.size, mtimeMs: st.mtimeMs };
      }).sort((a, b) => b.mtimeMs - a.mtimeMs);
      return sendJson(res, 200, { ok: true, dir: UPLOADS_DIR, items });
    }
    if (req.method === "POST" && urlPath === "/url/inspect") {
      const body = await readJsonBody(req);
      const info = await inspectUrl(body.url);
      return sendJson(res, 200, info);
    }
    if (req.method === "GET" && urlPath === "/tools") {
      return sendJson(res, 200, {
        ok: state.running,
        tool_count: state.tools.length,
        tools_list_bytes: state.toolsListBytes,
        tools: state.tools,
      });
    }
    if (req.method === "GET" && urlPath === "/prompts") {
      return sendJson(res, 200, {
        ok: state.running,
        prompts: state.prompts,
      });
    }
    if (req.method === "POST" && urlPath === "/session/restart") {
      const body = await readJsonBody(req);
      const payload = await startSession(body);
      return sendJson(res, 200, payload);
    }
    if (req.method === "POST" && urlPath === "/tools/call") {
      const body = await readJsonBody(req);
      if (!body || typeof body.name !== "string" || !body.name.trim()) {
        return sendJson(res, 400, { ok: false, error: "Missing tool name" });
      }
      const t0 = Date.now();
      const resp = await sendRpc("tools/call", {
        name: body.name.trim(),
        arguments: body.arguments && typeof body.arguments === "object" ? body.arguments : {},
      }, 60000);
      return sendJson(res, 200, {
        ok: true,
        latency_ms: Date.now() - t0,
        result: resp.result,
      });
    }
    if (req.method === "GET" && urlPath === "/config") {
      return sendJson(res, 200, {
        antigravity: readCurrentAntigravityConfig(),
        codex: readCurrentCodexConfig(),
      });
    }
    if (req.method === "POST" && urlPath === "/config/apply") {
      const body = await readJsonBody(req);
      const cfg = validateConfig(body);
      const current = readCurrentAntigravityConfig();
      if (!current.ok) {
        return sendJson(res, 404, { ok: false, error: current.error });
      }
      const backupPath = `${ANTIGRAVITY_CONFIG}.bak.${Date.now()}`;
      fs.copyFileSync(ANTIGRAVITY_CONFIG, backupPath);
      const next = current.config;
      next.mcpServers = next.mcpServers || {};
      next.mcpServers.rea = next.mcpServers.rea || {
        command: NODE_BIN,
        args: [REA_BIN, "mcp"],
        timeoutSeconds: 450,
      };
      next.mcpServers.rea.env = next.mcpServers.rea.env || {};
      if (cfg.families.length > 0) {
        next.mcpServers.rea.env.REA_MCP_TOOL_FAMILIES = cfg.families.join(",");
      } else {
        delete next.mcpServers.rea.env.REA_MCP_TOOL_FAMILIES;
      }
      next.mcpServers.rea.env.REA_MCP_OUTPUT_SCHEMA_PROFILE = cfg.outputSchemaProfile;
      if (cfg.toolCatalogProfile === "hot-cold") {
        next.mcpServers.rea.env.REA_MCP_TOOL_CATALOG_PROFILE = "hot-cold";
      } else {
        delete next.mcpServers.rea.env.REA_MCP_TOOL_CATALOG_PROFILE;
      }
      if (typeof body.timeoutSeconds === "number" && body.timeoutSeconds >= 10 && body.timeoutSeconds <= 3600) {
        next.mcpServers.rea.timeoutSeconds = Math.round(body.timeoutSeconds);
      }
      fs.writeFileSync(ANTIGRAVITY_CONFIG, JSON.stringify(next, null, 2) + "\n");
      return sendJson(res, 200, { ok: true, backupPath, config: next });
    }
    return sendJson(res, 404, { ok: false, error: "Not found" });
  } catch (err) {
    return sendJson(res, 400, { ok: false, error: String(err.message || err) });
  }
});

process.on("SIGINT", () => { stopChild(); process.exit(0); });
process.on("SIGTERM", () => { stopChild(); process.exit(0); });

server.listen(PORT, HOST, async () => {
  const addr = server.address();
  const actualPort = typeof addr === "object" && addr ? addr.port : PORT;
  console.log(`REA_BRIDGE_URL=http://${HOST}:${actualPort}`);
  console.log(`REA Tools Bridge listening on http://${HOST}:${actualPort}`);
  const initial = readCurrentAntigravityConfig();
  const envFams = process.env.REA_DEFAULT_FAMILIES;
  const bootCfg = envFams !== undefined
    ? {
        families: envFams.split(",").map((s) => s.trim()).filter(Boolean),
        outputSchemaProfile: process.env.REA_DEFAULT_OUTPUT_PROFILE || "off",
        toolCatalogProfile: process.env.REA_DEFAULT_CATALOG_PROFILE || "full",
      }
    : initial.ok
      ? {
          families: initial.summary.families,
          outputSchemaProfile: initial.summary.outputSchemaProfile,
          toolCatalogProfile: initial.summary.toolCatalogProfile,
        }
      : state.config;
  try {
    const h = await startSession(bootCfg);
    console.log(
      `Started rea mcp (pid=${h.pid}, tools=${h.stats.tool_count}, bytes=${h.stats.tools_list_bytes}, profile=${h.config.outputSchemaProfile})`
    );
  } catch (err) {
    console.error("Initial rea mcp startup failed:", err.message);
  }
});
