# REA Tools Native Android (`com.rea.tools` v7.2.0)

100% **pure native Android** APK (**zero WebView, zero Termux**) with an embedded ARM64 **Node.js v26.15.1** runtime (`lib/arm64-v8a/libnode_bin.so`), **all of `rea-agents` v7.2.0** (288 MCP tools across 19 families, 231 CLI commands, 6 prompts), **24 imported docs/skills** from `rea-chatgpt-plugin-7.2.1.zip`, and **automatic device model & adaptive screen detection**.

## Highlights

- **100% Native Android UI (no WebView)**: Pure Android SDK Views (`MainActivity.java`, `UiKit.java`, `CatalogStore.java`, `TargetStore.java`, `BridgeClient.java`, `DeviceProfile.java`). Instant startup and dark Material styling.
- **No Termux / No External Host Needed**:
  - `node` and its 10 shared libraries are patched strictly inside `.dynstr` with exact-length Android `PackageManager`-compatible names (`libnode_bin.so`, `libz_1.so`, `libcrypto_4.so`, `libssl_4.so`, `libicui18n_79.so`, `libicuuc_79.so`, `libicudata_79.so`, `libc++_shared.so`, `libsqlite3.so`, `libcares.so`, `libffi.so`) and bundled in `lib/arm64-v8a/` with `android:extractNativeLibs="true"` and `targetSdkVersion="31"`.
  - Runs natively from `ApplicationInfo.nativeLibraryDir` (Android 10–15 SELinux `W^X` compliant).
  - Bundles `$PREFIX/etc/tls/cert.pem` passed via `SSL_CERT_FILE` and `NODE_EXTRA_CA_CERTS` for offline HTTPS trust.
  - Extracts pure-JS `rea-agents` v7.2.0 + `rea-bridge.mjs` + `rea-chatgpt-plugin-7.2.1` docs once on first launch (`assets/rea-runtime.tar.gz`).
- **Auto-Detected Device & Adaptive Screen (`DeviceProfile.java`)**:
  - Detects manufacturer, model, device codename, hardware, Android version/API, CPU ABI (`ARM64 OK`), free/total RAM, screen pixels/dp, density DPI, `smallestScreenWidthDp`, and orientation.
  - Automatically adapts grid columns (`1` compact phone `<360dp`, `2` standard/large phone, `3–4` tablet/wide landscape), padding, typography scale, and max centered width on tablets/wide screens.
  - Updates live on rotation, split-screen, fold/unfold, or font-scale changes (`onConfigurationChanged`).
- **5 Native Tabs**:
  - **Home**: Live MCP payload budget meters, adaptive KPIs, **Auto-Detected Device** card, **Native ARM64 Engine** controls (`Start / Stop / Logs / Re-import`), **Run `rea` CLI** (231 commands), quick `binary_session` call, and scope presets.
  - **Tools**: Search and filter all 288 MCP tools across 19 families, inspect compact input schemas, and execute real `tools/call` calls against the embedded `rea mcp` server.
  - **Upload**: Native multi-file picker (`ACTION_OPEN_DOCUMENT`) for **APK / AAB / DEX**, **ZIP / Archive**, **Code / Text**, and **Any File (`*/*`)** (up to 150 MB), **Website Link / URL** manager with HTTPS inspection, **Paste Code** staging, streaming **SHA-256 / SHA-1 / MD5** hashing, and offline APK/ZIP inspection (`AndroidManifest.xml`, `resources.arsc`, `classes*.dex`, signatures, ABIs, first 80 entries).
  - **Config**: `REA_MCP_OUTPUT_SCHEMA_PROFILE` (`off` default vs `compact` 4,096-byte budget; `"full"` removed), `REA_MCP_TOOL_CATALOG_PROFILE` (`full` / `hot-cold`), `REA_MCP_TOOL_FAMILIES` checkboxes, `timeoutSeconds`, live restart of embedded `rea mcp`, and copy/share generators for `mcp_config.json`, `config.toml`, and `rea setup`.
  - **Docs**: All 6 bundled MCP prompts plus all 24 imported `rea-chatgpt-plugin-7.2.1` skill & reference docs readable offline.

## Build from Source (on-device ARM64 AGY/Linux)

1. Stage normalized native libraries (`lib/arm64-v8a/*.so`), `cert.pem`, `plugin-data.js`, and `rea-runtime.tar.gz`:
   ```bash
   python pack_runtime.py
   ```
2. Compile, align `resources.arsc`, sign, and verify (requires `openjdk-21`, `aapt2`, `d8`, `apksigner`, `python`, and `~/.cache/rea-apk-sdk/android.jar`):
   ```bash
   bash build.sh "/storage/emulated/0/Download/REA-Tools.apk"
   ```

## License & Notes

- Prebuilt signed APKs are attached to **GitHub Releases** (large binary assets are excluded from git history via `.gitignore`).
- Requires an ARM64 (`arm64-v8a`) Android 7.0+ (`minSdkVersion 24`) device.
- Native desktop-only analysis engines (Ghidra, IDA, Hopper, JADX, Kuna) are not supported on Android.
