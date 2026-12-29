# REA Tools Native Android (`com.rea.tools` v7.2.2)

100% **pure native Android** APK (**zero WebView, zero Termux**) with a **PCAPdroid-inspired dark Material dashboard** (`#121212` canvas, `#1E1E1E` surfaces, `#26A69A` teal accent, top AppBar Start/Stop control, underlined tab strip, circular status orb, and live `LOG` console). Embeds the full **`rea-agents` v7.2.0** release from [`morluto/rea`](https://github.com/morluto/rea) via ARM64 **Node.js v26.15.1** (`lib/arm64-v8a/libnode_bin.so`), with all **288 MCP tools**, **231 CLI commands**, **6 prompts**, **27 offline docs/skills**, and **automatic device model & adaptive screen detection**.

## Highlights

- **PCAPdroid-Style Material Dashboard (zero WebView)**: Pure Android SDK Views (`MainActivity.java`, `UiKit.java`, `CatalogStore.java`, `TargetStore.java`, `BridgeClient.java`, `DeviceProfile.java`) with top AppBar `▶ START` / `■ STOP` button, live status pill, underlined 5-tab strip (`STATUS | TOOLS | TARGETS | LOG | CONFIG`), circular status orb, and 3-column telemetry bar.
- **No Termux / No External Host Needed**:
  - `node` and its 10 shared libraries are patched strictly inside `.dynstr` with exact-length Android `PackageManager`-compatible names (`libnode_bin.so`, `libz_1.so`, `libcrypto_4.so`, `libssl_4.so`, `libicui18n_79.so`, `libicuuc_79.so`, `libicudata_79.so`, `libc++_shared.so`, `libsqlite3.so`, `libcares.so`, `libffi.so`) and bundled in `lib/arm64-v8a/` with `android:extractNativeLibs="true"` and `targetSdkVersion="31"`.
  - Runs natively from `ApplicationInfo.nativeLibraryDir` (Android 10–15 SELinux `W^X` compliant).
  - Bundles `$PREFIX/etc/tls/cert.pem` passed via `SSL_CERT_FILE` and `NODE_EXTRA_CA_CERTS` for offline HTTPS trust.
  - Extracts pure-JS `rea-agents` v7.2.0 + `rea-bridge.mjs` + `rea-chatgpt-plugin-7.2.1` docs once on first launch (`assets/rea-runtime.tar.gz`).
- **Auto-Detected Device & Adaptive Screen (`DeviceProfile.java`)**:
  - Detects manufacturer, model, device codename, hardware, Android version/API, CPU ABI (`ARM64 OK`), free/total RAM, screen pixels/dp, density DPI, `smallestScreenWidthDp`, and orientation.
  - Automatically adapts grid columns (`1` compact phone `<360dp`, `2` standard/large phone, `3–4` tablet/wide landscape), padding, typography scale, and max centered width on tablets/wide screens.
  - Updates live on rotation, split-screen, fold/unfold, or font-scale changes (`onConfigurationChanged`).
- **5 Material Tabs**:
  - **STATUS**: Circular Start/Stop status orb (`READY / WAIT / ACTIVE / ERROR`), 3-column telemetry (`ACTIVE SCOPE`, `CATALOG`, `TARGETS`), live MCP payload budget meters, adaptive KPIs, **Auto-Detected Device** card, **Native ARM64 Engine** controls, **Run `rea` CLI** (231 commands), quick `binary_session` call, and scope presets.
  - **TOOLS**: Switch between **MCP Tools (288)** (19 families, compact input schemas, live `tools/call`) and **CLI Commands (231)** (searchable full list from `rea --help` with **Load `--help`**, **Insert Uploaded File**, **Run Command**, and **Copy Cmd**).
  - **TARGETS**: Native multi-file picker (`ACTION_OPEN_DOCUMENT`) for **APK / AAB / DEX**, **ZIP / Archive**, **Code / Text**, and **Any File (`*/*`)** (up to 150 MB), **Website Link / URL** manager with HTTPS inspection, **Paste Code** staging, streaming **SHA-256 / SHA-1 / MD5** hashing, offline APK/ZIP inspection, and one-tap `rea` analysis presets (`open_binary`, `inspect-artifact`, `inspect-byte-entropy`, `inspect-file-strings`, `audit-release-exposure`).
  - **LOG**: Live monospace console of embedded Node.js + `rea mcp` stdout/stderr with **Refresh**, **Copy**, and **Re-import**.
  - **CONFIG**: Unified **Settings** (`REA_MCP_OUTPUT_SCHEMA_PROFILE`, `REA_MCP_TOOL_CATALOG_PROFILE`, `REA_MCP_TOOL_FAMILIES`, `timeoutSeconds`, live restart, `mcp_config.json` / `config.toml` / `rea setup`) and **Docs & Prompts** (upstream `morluto/rea`, 6 MCP prompts, 27 offline skill/reference docs).

## Upstream Compatibility Notes

- Upstream source: <https://github.com/morluto/rea> (latest release `rea-agents-7.2.0`, published 2026-12-17).
- Desktop-only external engines (**Ghidra, IDA, Hopper, JADX, Kuna, desktop Chromium/Playwright**) are not supported on Android ARM64; all pure-JS static, artifact, strings, entropy, layout, session, upload, HTTPS URL inspection, CLI, and MCP features are bundled and runnable offline.

## Build from Source (on-device ARM64 AGY/Linux)

1. Stage normalized native libraries (`lib/arm64-v8a/*.so`), `cert.pem`, `plugin-data.js`, and `rea-runtime.tar.gz`:
   ```bash
   python pack_runtime.py
   ```
2. Compile, align `resources.arsc`, sign, and verify (requires `openjdk-21`, `aapt2`, `d8`, `apksigner`, `python`, and `~/.cache/android-sdk/android-35.jar`):
   ```bash
   bash build.sh "/storage/emulated/0/Download/REA-Tools.apk"
   ```

## License & Releases

- Prebuilt signed APKs are attached to **GitHub Releases** (large binary assets are excluded from git history via `.gitignore`).
- Requires an ARM64 (`arm64-v8a`) Android 7.0+ (`minSdkVersion 24`) device.
