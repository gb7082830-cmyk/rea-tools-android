# REA Tools Native Android (`com.rea.tools` v7.2.2)

100% **pure native Android** APK (**zero WebView, zero Termux**) with a **dark Material dashboard** (`#121212` canvas, `#1E1E1E` surfaces, `#26A69A` teal accent, top AppBar `▶ START` / `■ STOP` control, underlined 5-tab strip, circular status orb, and live `LOG` console). Embeds the full **`rea-agents` v7.2.0** release from [`morluto/rea`](https://github.com/morluto/rea) via ARM64 **Node.js v26.15.1** (`lib/arm64-v8a/libnode_bin.so`), with all **288 MCP tools**, **231 CLI commands**, **6 prompts**, **27 offline docs/skills**, and **automatic device model & adaptive screen detection**.

## Demo Video

<video src="https://github.com/gb7082830-cmyk/rea-tools-android/releases/download/v7.2.2/rea-tools-demo.mp4" controls width="360">
  Your browser does not support embedded video.
</video>

- **Direct video file (in repo)**: [`docs/rea-tools-demo.mp4`](docs/rea-tools-demo.mp4)
- **Release download**: [`rea-tools-demo.mp4`](https://github.com/gb7082830-cmyk/rea-tools-android/releases/download/v7.2.2/rea-tools-demo.mp4)
- **Preview frame**:

![REA Tools Native Android Demo Preview](docs/rea-tools-preview.png)

---

## How Tools Run Inside the APK (Architecture)

```text
┌──────────────────────────────────────────────────────────────────────┐
│                   REA Tools APK (com.rea.tools)                      │
│                   Pure Native Android Views (No WebView)             │
│                                                                      │
│   [STATUS]      [TOOLS]       [TARGETS]       [LOG]       [CONFIG]   │
│      │             │              │             │            │       │
│      └─────────────┴──────────────┼─────────────┴────────────┘       │
│                                   ▼                                  │
│                   BridgeClient.java (127.0.0.1 HTTP)                 │
│                                   │                                  │
│             ┌─────────────────────┴─────────────────────┐            │
│             ▼                                           ▼            │
│   POST /cli/run                               POST /tools/call       │
│   POST /url/inspect                           POST /session/restart  │
│   POST /upload/raw                            GET  /health           │
│             │                                           │            │
│             └─────────────────────┬─────────────────────┘            │
│                                   ▼                                  │
│       lib/arm64-v8a/libnode_bin.so  (Node.js v26.15.1 ARM64)         │
│       + 10 .dynstr-patched .so libs in nativeLibraryDir              │
│       + bundled etc/tls/cert.pem (SSL_CERT_FILE)                     │
│                                   │                                  │
│       ┌───────────────────────────┴───────────────────────────┐      │
│       ▼                                                       ▼      │
│  rea-bridge.mjs (loopback :0)                     rea.mjs (v7.2.0)   │
│  spawns stdio MCP server directly                 288 MCP tools      │
│  (skips Android doctor baseline gate)             231 CLI commands   │
└──────────────────────────────────────────────────────────────────────┘
```

### Step-by-step execution flow (no Termux, no PC)

1. **Install (`targetSdkVersion="31"`, `android:extractNativeLibs="true"`)**:
   - Android's `PackageManager` extracts `libnode_bin.so` and its 10 `.dynstr`-normalized shared libraries (`libz_1.so`, `libcrypto_4.so`, `libssl_4.so`, `libicui18n_79.so`, `libicuuc_79.so`, `libicudata_79.so`, `libc++_shared.so`, `libsqlite3.so`, `libcares.so`, `libffi.so`) into `ApplicationInfo.nativeLibraryDir`, which grants the native SELinux execute context required on Android 10–15.
2. **First launch extraction (`RuntimeManager.java`)**:
   - Unpacks `assets/rea-runtime.tar.gz` (pure-JS `rea-agents` v7.2.0 + `rea-bridge.mjs` + `rea-chatgpt-plugin-7.2.1` docs) and `assets/cert.pem` once into app-private `files/runtime/`.
   - Subsequent launches skip extraction (checked via `.installed_version`).
3. **Engine startup**:
   - Launches `libnode_bin.so rea-bridge.mjs` with `LD_LIBRARY_PATH=<nativeLibraryDir>`, `SSL_CERT_FILE=<cert.pem>`, `NODE_EXTRA_CA_CERTS=<cert.pem>`, `REA_BRIDGE_PORT=0` (free loopback port on `127.0.0.1`), and your saved `REA_MCP_TOOL_FAMILIES` / `REA_MCP_OUTPUT_SCHEMA_PROFILE` / `REA_MCP_TOOL_CATALOG_PROFILE`.
   - `rea-bridge.mjs` spawns `rea.mjs mcp` directly over stdio (bypassing `rea mcp doctor`'s `baseline_unavailable` check on Android), prints `REA_BRIDGE_URL=http://127.0.0.1:<port>`, and the **`STATUS`** orb turns **green `ACTIVE`**.
4. **How to know if the engine is running**:
   - **Green `ACTIVE`** orb = running; tap **`Run binary_session`**, CLI commands, or MCP tools.
   - **Yellow `WAIT` / `%`** orb = unpacking or booting; wait a few seconds.
   - **Teal `READY`** orb = stopped; tap the orb or **`▶ START`** in the top AppBar.
   - **Red `ERROR`** orb = stopped with an error; open the **`LOG`** tab to read exact stdout/stderr.

---

## Which Tools RUN on Android vs Need a Desktop PC

| Feature / Tool Group | Runs in APK (Android ARM64)? | Notes |
| --- | :---: | --- |
| Node.js `v26.15.1` (`libnode_bin.so`) | **YES** | Runs natively from `nativeLibraryDir`, offline |
| `rea --version`, `--help`, `capabilities`, `doctor --json` | **YES** | Executed via `POST /cli/run` (`shell: false`) |
| `session` tools (`binary_session`, `open_binary`, `close_binary`, `get_evidence_bundle`) | **YES** | 25 tools, default scope |
| `artifact` tools (inventory, comparisons, static inspection, metadata) | **YES** | 34 tools, default scope |
| `inspect-artifact`, `inspect-byte-entropy`, `inspect-file-strings`, `audit-release-exposure` | **YES** | One-tap buttons in `TARGETS` dialog |
| Upload APK / ZIP / Code / Any File + SHA-256 / SHA-1 / MD5 | **YES** | Native Java streaming (`TargetStore.java`), up to 150 MB |
| Offline APK/ZIP structure inspection | **YES** | `AndroidManifest.xml`, `resources.arsc`, `classes*.dex`, certs, ABIs, entries |
| Website URL inspection (`http://` / `https://`) | **YES** | Uses bundled `cert.pem` TLS CA store |
| `CONFIG` (`REA_MCP_OUTPUT_SCHEMA_PROFILE`: `off`/`compact`, `hot-cold`) | **YES** | Restarts embedded `rea mcp` live |
| `LOG` console & 27 offline Docs / 6 Prompts | **YES** | Instant offline reading |
| **Ghidra**, **IDA Pro**, **Hopper**, **JADX**, **Kuna** | **NO** | Desktop-only external reverse-engineering engines |
| **Playwright / Chromium** live browser capture & **Electron** hooks | **NO** | Requires desktop Chromium / Electron runtime |
| **GDB / Rizin / Cutter** live debuggers & **Frida** host attach | **NO** | Requires native host debugger / USB target setup |

---

## Detailed Examples

### Example 1 — Check engine health & `rea` version (`STATUS` tab)
1. Wait until the circular orb on **`STATUS`** turns **green `ACTIVE`**.
2. Tap **`--version`** chip under **Run `rea` CLI** (or type `--version` and tap **`Run`**).
   - Output:
     ```text
     [exit 0 · 3112 ms]
     7.2.0
     ```
3. Tap **`Run binary_session`** to test live MCP JSON-RPC execution:
   - Calls `POST http://127.0.0.1:<port>/tools/call` with `{ "name": "binary_session", "arguments": {} }`.
   - Returns structured session state + server identity (`rea` `7.2.0`, protocol `2024-11-05`).

### Example 2 — Inspect an uploaded APK or ZIP (`TARGETS` tab)
1. Open **`TARGETS`** → tap **`APK / AAB / DEX`** (or **`ZIP / Archive`**, **`Code / Text`**, **`Any File (*/*)`**).
2. Select any file (e.g. `sample.apk`) via Android's document picker — no broad storage permission required.
3. Immediately offline (even without the Node engine running), the app computes and displays:
   ```text
   SHA-256: 57e5cbf4ca950beb7c6af90856acf1372d312c6d36f8a14472ff889e7335d755
   SHA-1:   ...
   MD5:     ...
   Entries: 42 · Unpacked: 96.4 MiB
   Manifest: yes · resources.arsc: yes · DEX: 1
   Signatures: 0 · Native libs: 11 · ABIs: ["arm64-v8a"]
   ```
4. Tap **`inspect-artifact`**, **`inspect-byte-entropy`**, **`inspect-file-strings`**, or **`audit-release-exposure`** right inside the dialog to run the real `rea` CLI command against that file.
5. Or tap **`open_binary`** to open the **`TOOLS`** dialog pre-filled with `{ "path": "<app-private>/files/uploads/<id>_sample.apk" }`.

### Example 3 — Run any of the 231 CLI commands (`TOOLS` tab)
1. Open **`TOOLS`** → tap **`CLI Commands (231)`**.
2. Search (e.g. `entropy`, `strings`, `artifact`, `doctor`).
3. Tap **`rea inspect-byte-entropy`**.
4. Tap **`Load --help`** to view flags offline, or tap **`Insert Uploaded File`** to append your staged file path, then tap **`Run Command`**.

```text
rea inspect-byte-entropy "/data/user/0/com.rea.tools/files/uploads/<id>_sample.apk"
```

### Example 4 — Inspect a website URL (`TARGETS` tab)
1. Open **`TARGETS`** → **Website Link / URL**.
2. Enter `https://api.github.com/zen` (label: `GitHub Zen`) → tap **`Add URL`**.
3. Tap **`Inspect URL`** — executes `POST /url/inspect` inside `libnode_bin.so` using the bundled `cert.pem` TLS store and returns HTTP status, latency, headers, `content-type`, and page `<title>` / snippet.

### Example 5 — Trim MCP payload & RAM usage (`CONFIG` tab)
Especially helpful on phones with ~1 GiB free RAM (for example, Xiaomi Redmi Note 9 Pro Max below):
1. Open **`CONFIG` → `Settings`**.
2. Set:
   - `REA_MCP_OUTPUT_SCHEMA_PROFILE`: **`off`** (default — omits output schemas; `"full"` was removed)
   - `REA_MCP_TOOL_CATALOG_PROFILE`: **`full`** (or **`hot-cold`** for minimal RAM: 4 hot tools + `discover_tools`)
   - `REA_MCP_TOOL_FAMILIES`: **`session,artifact`** (`59` tools, `120,814` bytes vs `288` tools, `477,851` bytes `off` / `914,888` bytes `compact`)
3. Tap **`Apply & Restart Embedded rea mcp`**.
4. Copy or share the generated **`mcp_config.json`**, **`config.toml`**, or **`rea setup --tool-families session,artifact --yes`**.

```json
{
  "mcpServers": {
    "rea": {
      "env": {
        "REA_MCP_TOOL_FAMILIES": "session,artifact",
        "REA_MCP_OUTPUT_SCHEMA_PROFILE": "off"
      },
      "command": "node",
      "args": ["rea", "mcp"],
      "timeoutSeconds": 450
    }
  }
}
```

### Example 6 — Troubleshooting with `LOG` tab
If the orb ever shows red **`ERROR`** or stays on **`WAIT`**:
1. Tap the **`LOG`** tab to see live stdout/stderr from `libnode_bin.so`, `rea-bridge.mjs`, and `rea mcp`.
2. Tap **`Copy`** to share the log, or **`Re-import`** if first-launch extraction was interrupted.

---

## Live Auto-Detected Device Output (Example)

Tested output from `DeviceProfile.java` on a real device:

```text
Model:       Xiaomi Redmi Note 9 Pro Max (brand: Redmi, device: excalibur)
Hardware:    qcom
Android:     12 (API 31)
CPU ABI:     arm64-v8a, armeabi-v7a, armeabi [ARM64 OK]
RAM:         1083 MiB free / 5580 MiB total
Screen:      1080×2400 px (393×820 dp)
Density:     440 dpi · sw392dp · Portrait
Auto Layout: Standard Phone · 2 cols · pad 12dp · scale 1.00x
```

Adaptive rules (`onConfigurationChanged` updates live on rotation/split-screen/fold/font-scale):
- **Compact Phone** (`sw < 360dp`): `1` col, `8dp` pad, `0.92x` font scale
- **Standard Phone** (`360–411dp`): `2` cols, `12dp` pad, `1.00x` font scale
- **Large Phone** (`412–599dp`): `2` cols, `14dp` pad, `1.02x` font scale
- **Wide Landscape Phone** (`width >= 640dp`): `4` cols, `16dp` pad, centered `900dp` max width
- **Tablet** (`sw >= 600dp`): `3–4` cols, `18dp` pad, `1.06x` font scale, centered `960dp` max width

---

## Upstream Attribution

- Upstream engine: [`morluto/rea`](https://github.com/morluto/rea) (latest release: `rea-agents-7.2.0`, published 2026-12-17).
- Offline docs inside **`CONFIG` → `Docs & Prompts`**: `morluto/rea` (`README.md`, `DISCLAIMER.md`, `LICENSE`), 6 MCP prompts, and 24 `rea-chatgpt-plugin-7.2.1` skill & reference guides.

## Build from Source (on-device ARM64 AGY/Linux)

1. Stage normalized native libraries (`lib/arm64-v8a/*.so`), `cert.pem`, `plugin-data.js`, and `rea-runtime.tar.gz`:
   ```bash
   python pack_runtime.py
   ```
2. Compile, align `resources.arsc`, sign, and verify (requires `openjdk-21`, `aapt2`, `d8`, `apksigner`, `python`, and `~/.cache/android-sdk/android-35.jar`):
   ```bash
   bash build.sh "/storage/emulated/0/Download/REA-Tools.apk"
   ```

## Releases & Requirements

- Prebuilt signed APKs are attached to [GitHub Releases](https://github.com/gb7082830-cmyk/rea-tools-android/releases) (large binary runtime files are excluded from git history via `.gitignore`).
- Requires an ARM64 (`arm64-v8a`) Android 7.0+ (`minSdkVersion 24`, `targetSdkVersion 31`) device.
