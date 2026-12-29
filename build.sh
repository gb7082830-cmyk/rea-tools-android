#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="${PROJECT_DIR}/app"
OUT_APK="${1:-/storage/emulated/0/Download/REA-Tools.apk}"

SDK_DIR="${REA_APK_SDK_DIR:-${HOME}/.cache/rea-apk-sdk}"
if [[ -z "${ANDROID_JAR:-}" ]]; then
  if [[ -f "${HOME}/.cache/android-sdk/android-35.jar" ]]; then
    ANDROID_JAR="${HOME}/.cache/android-sdk/android-35.jar"
  else
    ANDROID_JAR="${SDK_DIR}/android.jar"
  fi
fi
KEYSTORE="${KEYSTORE:-${SDK_DIR}/debug.keystore}"
BUILD_DIR="${BUILD_DIR:-${HOME}/usr/tmp/rea-apk-build}"

if [[ ! -f "${ANDROID_JAR}" ]]; then
  echo "Missing android.jar at ${ANDROID_JAR}" >&2
  exit 1
fi

if [[ -z "${JAVA_HOME:-}" && -d "${PREFIX}/lib/jvm/java-21-openjdk" ]]; then
  export JAVA_HOME="${PREFIX}/lib/jvm/java-21-openjdk"
fi
if [[ -n "${JAVA_HOME:-}" && -d "${JAVA_HOME}/bin" ]]; then
  export PATH="${JAVA_HOME}/bin:${PATH}"
fi
for tool in aapt2 javac d8 apksigner keytool python; do
  if ! command -v "${tool}" >/dev/null 2>&1; then
    echo "Missing required tool: ${tool}" >&2
    exit 1
  fi
done

if [[ ! -f "${KEYSTORE}" ]]; then
  mkdir -p "${SDK_DIR}"
  keytool -genkeypair -v \
    -keystore "${KEYSTORE}" \
    -storepass android \
    -alias androiddebugkey \
    -keypass android \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=REA Tools,O=Local,C=US"
fi

rm -rf "${BUILD_DIR}"
mkdir -p "${BUILD_DIR}/gen" "${BUILD_DIR}/classes" "${BUILD_DIR}/dex" "${BUILD_DIR}/assets_stage"

echo "[1/5] Staging native assets (catalog, cli-commands, plugin docs, cert.pem, rea-runtime.tar.gz)..."
for f in catalog.json cli-commands.json plugin-data.js cert.pem rea-runtime.tar.gz; do
  if [[ ! -f "${APP_DIR}/assets/${f}" ]]; then
    echo "Missing ${APP_DIR}/assets/${f}. Run pack_runtime.py first." >&2
    exit 1
  fi
  cp "${APP_DIR}/assets/${f}" "${BUILD_DIR}/assets_stage/${f}"
done

if [[ ! -f "${APP_DIR}/lib/arm64-v8a/libnode_bin.so" ]]; then
  echo "Missing ${APP_DIR}/lib/arm64-v8a/libnode_bin.so. Run pack_runtime.py first." >&2
  exit 1
fi

echo "[2/5] Compiling and linking Android resources with aapt2..."
aapt2 compile --dir "${APP_DIR}/res" -o "${BUILD_DIR}/res_compiled.zip"
aapt2 link \
  -o "${BUILD_DIR}/base.apk" \
  -I "${ANDROID_JAR}" \
  -0 gz \
  --manifest "${APP_DIR}/AndroidManifest.xml" \
  --java "${BUILD_DIR}/gen" \
  -A "${BUILD_DIR}/assets_stage" \
  --auto-add-overlay \
  "${BUILD_DIR}/res_compiled.zip"

echo "[3/5] Compiling pure native Java sources with javac..."
javac -source 11 -target 11 \
  -classpath "${ANDROID_JAR}" \
  -d "${BUILD_DIR}/classes" \
  "${BUILD_DIR}/gen/com/rea/tools/R.java" \
  "${APP_DIR}/src/com/rea/tools/DeviceProfile.java" \
  "${APP_DIR}/src/com/rea/tools/UiKit.java" \
  "${APP_DIR}/src/com/rea/tools/CatalogStore.java" \
  "${APP_DIR}/src/com/rea/tools/BridgeClient.java" \
  "${APP_DIR}/src/com/rea/tools/TargetStore.java" \
  "${APP_DIR}/src/com/rea/tools/RuntimeManager.java" \
  "${APP_DIR}/src/com/rea/tools/MainActivity.java"

echo "[4/5] Converting bytecode to DEX with d8..."
mapfile -t CLASS_FILES < <(find "${BUILD_DIR}/classes" -name "*.class" | sort)
d8 --min-api 24 --lib "${ANDROID_JAR}" --output "${BUILD_DIR}/dex" "${CLASS_FILES[@]}"

echo "[5/5] Packaging native libs, 4-byte aligning resources.arsc, signing & verifying..."
python - "${BUILD_DIR}/base.apk" "${BUILD_DIR}/dex/classes.dex" "${APP_DIR}/lib/arm64-v8a" "${BUILD_DIR}/aligned.apk" <<'PY'
import os, pathlib, struct, sys, zipfile

base_apk, dex_path, lib_dir, out_apk = sys.argv[1], sys.argv[2], pathlib.Path(sys.argv[3]), sys.argv[4]

with zipfile.ZipFile(base_apk, "r") as zin, zipfile.ZipFile(out_apk, "w") as zout:
    # 1. Put uncompressed resources.arsc first for natural 4-byte alignment (30 + 14 = 44).
    arsc_info = zin.getinfo("resources.arsc")
    out_arsc = zipfile.ZipInfo("resources.arsc")
    out_arsc.date_time = (2026, 1, 1, 0, 0, 0)
    out_arsc.external_attr = 0o644 << 16
    out_arsc.compress_type = zipfile.ZIP_STORED
    zout.fp.flush()
    header_end = zout.fp.tell() + 30 + len("resources.arsc")
    pad = (4 - (header_end % 4)) % 4
    if pad > 0:
        if pad < 4:
            pad += 4
        out_arsc.extra = struct.pack("<HH", 0xD935, pad - 4) + b"\x00" * (pad - 4)
    zout.writestr(out_arsc, zin.read(arsc_info.filename))

    # 2. Copy remaining base entries (manifest, res, assets).
    for info in zin.infolist():
        if info.filename == "resources.arsc":
            continue
        oi = zipfile.ZipInfo(info.filename)
        oi.date_time = (2026, 1, 1, 0, 0, 0)
        oi.external_attr = 0o644 << 16
        oi.compress_type = info.compress_type
        zout.writestr(oi, zin.read(info.filename))

    # 3. Add classes.dex.
    dex_oi = zipfile.ZipInfo("classes.dex")
    dex_oi.date_time = (2026, 1, 1, 0, 0, 0)
    dex_oi.external_attr = 0o644 << 16
    dex_oi.compress_type = zipfile.ZIP_DEFLATED
    zout.writestr(dex_oi, pathlib.Path(dex_path).read_bytes())

    # 4. Add normalized ARM64 native libraries (DEFLATED; extractNativeLibs=true extracts on install).
    for so in sorted(lib_dir.glob("*.so")):
        arc = f"lib/arm64-v8a/{so.name}"
        soi = zipfile.ZipInfo(arc)
        soi.date_time = (2026, 1, 1, 0, 0, 0)
        soi.external_attr = 0o755 << 16
        soi.compress_type = zipfile.ZIP_DEFLATED
        zout.writestr(soi, so.read_bytes(), compresslevel=6)
        print(f"  bundled {arc} ({so.stat().st_size / 1024 / 1024:.2f} MiB)")
PY

mkdir -p "$(dirname "${OUT_APK}")"
apksigner sign \
  --ks "${KEYSTORE}" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --out "${OUT_APK}" \
  "${BUILD_DIR}/aligned.apk"

apksigner verify --verbose --print-certs "${OUT_APK}"
python - "${OUT_APK}" <<'PY'
import sys, zipfile
apk = sys.argv[1]
with zipfile.ZipFile(apk, "r") as z, open(apk, "rb") as f:
    for info in z.infolist():
        if info.filename == "resources.arsc":
            f.seek(info.header_offset + 26)
            fn_len = int.from_bytes(f.read(2), "little")
            ex_len = int.from_bytes(f.read(2), "little")
            data_off = info.header_offset + 30 + fn_len + ex_len
            print(f"resources.arsc: compress={info.compress_type}, data_offset={data_off}, align4={data_off % 4 == 0}")
            if info.compress_type != 0 or data_off % 4 != 0:
                raise SystemExit("ERROR: resources.arsc alignment check failed")
    libs = [n for n in z.namelist() if n.startswith("lib/arm64-v8a/") and n.endswith(".so")]
    print(f"native libs bundled: {len(libs)}")
    assert "lib/arm64-v8a/libnode_bin.so" in libs, "Missing libnode_bin.so!"
PY
rm -rf "${BUILD_DIR}"
ls -lh "${OUT_APK}"
echo "Built native standalone APK: ${OUT_APK}"
