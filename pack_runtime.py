#!/usr/bin/env python3
"""
Prepare standalone native Android ARM64 assets for REA Tools APK:
1. Copy Termux/AGY Node.js -> app/lib/arm64-v8a/libnode_bin.so and its 10 shared libs
   with Android PackageManager-compatible unversioned SONAME/DT_NEEDED names
   (patched strictly inside each ELF's .dynstr section).
2. Bundle $PREFIX/etc/tls/cert.pem -> app/assets/cert.pem for isolated HTTPS trust.
3. Pack rea-agents v7.2.0 + rea-bridge.mjs + rea-chatgpt-plugin-7.2.1 docs into
   app/assets/rea-runtime.tar.gz (no duplicated native binaries!).
4. Generate app/assets/plugin-data.js for instant offline browsing.
"""
import io
import json
import os
import pathlib
import re
import shutil
import subprocess
import tarfile
import zipfile

PROJECT_DIR = pathlib.Path(__file__).resolve().parent
PREFIX = pathlib.Path(os.environ.get("PREFIX", "/data/user/0/com.agy/files/usr"))
NODE_BIN = PREFIX / "bin" / "node"
LIB_DIR = PREFIX / "lib"
CERT_PEM = PREFIX / "etc" / "tls" / "cert.pem"
REA_SRC = LIB_DIR / "node_modules" / "rea-agents"
BRIDGE_SRC = PROJECT_DIR / "bridge" / "rea-bridge.mjs"
PLUGIN_ZIP = pathlib.Path("/storage/emulated/0/Download/rea-chatgpt-plugin-7.2.1.zip")

APP_DIR = PROJECT_DIR / "app"
JNI_DIR = APP_DIR / "lib" / "arm64-v8a"
ASSETS_DIR = APP_DIR / "assets"
OUT_TAR = ASSETS_DIR / "rea-runtime.tar.gz"
OLD_TAR = ASSETS_DIR / "runtime-arm64.tar.gz"
OUT_CERT = ASSETS_DIR / "cert.pem"
OUT_PLUGIN_JS = ASSETS_DIR / "plugin-data.js"

# Exact-length replacements for Android's PackageManager (^lib.*\.so$ requirement).
SONAME_MAP = {
    "libz.so.1": "libz_1.so",
    "libcrypto.so.4": "libcrypto_4.so",
    "libssl.so.4": "libssl_4.so",
    "libicui18n.so.79": "libicui18n_79.so",
    "libicuuc.so.79": "libicuuc_79.so",
    "libicudata.so.79": "libicudata_79.so",
}

for old_name, new_name in SONAME_MAP.items():
    assert len(old_name) == len(new_name), f"Length mismatch: {old_name} vs {new_name}"

REQUIRED_LIBS = [
    "libicudata.so.79",
    "libcrypto.so.4",
    "libicui18n.so.79",
    "libicuuc.so.79",
    "libc++_shared.so",
    "libsqlite3.so",
    "libssl.so.4",
    "libcares.so",
    "libffi.so",
    "libz.so.1",
]

REA_INCLUDE_ROOTS = [
    "package.json",
    "mcp.json",
    "LICENSE",
    "README.md",
    "DISCLAIMER.md",
    "THIRD_PARTY_NOTICES.md",
    "scripts",
    "dist",
    "node_modules",
    "bridge",
    "skills",
    "native",
]

SKIP_DIR_SUBSTRINGS = (
    "/node_modules/.bin",
    "/@lydell/node-pty-darwin-",
    "/@lydell/node-pty-win32-",
    "/@lydell/node-pty-linux-x64",
    "/@napi-rs/lzma-darwin-",
    "/@napi-rs/lzma-win32-",
    "/@napi-rs/lzma-linux-x64-",
    "/@napi-rs/lzma-linux-arm64-musl",
)


def should_skip(rel_posix: str) -> bool:
    return any(s in rel_posix for s in SKIP_DIR_SUBSTRINGS)


def find_dynstr_range(elf_path: pathlib.Path):
    out = subprocess.check_output(["readelf", "-SW", str(elf_path)], text=True)
    # Example: "  [ 7] .dynstr           STRTAB          0000000000012340 012340 004567 00   A  0   0  1"
    m = re.search(r"\]\s+\.dynstr\s+STRTAB\s+[0-9a-fA-F]+\s+([0-9a-fA-F]+)\s+([0-9a-fA-F]+)", out)
    if not m:
        raise RuntimeError(f"Could not find .dynstr in {elf_path}")
    return int(m.group(1), 16), int(m.group(2), 16)


def patch_elf_dynstr(src_path: pathlib.Path, dst_path: pathlib.Path):
    data = bytearray(src_path.read_bytes())
    off, size = find_dynstr_range(src_path)
    section = bytes(data[off : off + size])
    patched = section
    replacements = 0
    for old_name, new_name in SONAME_MAP.items():
        old_b = b"\x00" + old_name.encode("ascii") + b"\x00"
        new_b = b"\x00" + new_name.encode("ascii") + b"\x00"
        count = patched.count(old_b)
        if count > 0:
            patched = patched.replace(old_b, new_b)
            replacements += count
        # Also handle edge case if string sits at offset 0 of .dynstr
        if patched.startswith(old_name.encode("ascii") + b"\x00"):
            patched = new_name.encode("ascii") + b"\x00" + patched[len(old_name) + 1 :]
            replacements += 1
    assert len(patched) == len(section), f".dynstr length changed for {dst_path}"
    data[off : off + size] = patched
    dst_path.write_bytes(data)
    os.chmod(dst_path, 0o755)
    return replacements


def add_bytes(tf: tarfile.TarFile, arcname: str, data: bytes, mode: int = 0o644):
    ti = tarfile.TarInfo(arcname)
    ti.size = len(data)
    ti.mode = mode
    ti.mtime = 0
    tf.addfile(ti, io.BytesIO(data))


def main():
    ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    if OLD_TAR.exists():
        OLD_TAR.unlink()
    if JNI_DIR.exists():
        shutil.rmtree(JNI_DIR)
    JNI_DIR.mkdir(parents=True, exist_ok=True)

    # 1. Stage & normalize Node + 10 shared libs into app/lib/arm64-v8a/
    print("Normalizing ARM64 Node.js + 10 shared libs into app/lib/arm64-v8a/ ...")
    node_dst = JNI_DIR / "libnode_bin.so"
    n = patch_elf_dynstr(NODE_BIN, node_dst)
    print(f"  libnode_bin.so ({node_dst.stat().st_size / 1024 / 1024:.2f} MiB, {n} .dynstr patches)")

    for orig_name in REQUIRED_LIBS:
        src = (LIB_DIR / orig_name).resolve()
        if not src.exists():
            raise SystemExit(f"Missing required lib: {src}")
        out_name = SONAME_MAP.get(orig_name, orig_name)
        dst = JNI_DIR / out_name
        pcount = patch_elf_dynstr(src, dst)
        print(f"  {out_name:20s} ({dst.stat().st_size / 1024 / 1024:.2f} MiB, {pcount} .dynstr patches)")

    # 2. Bundle TLS CA certificate store for offline HTTPS inside isolated Node
    if not CERT_PEM.exists():
        raise SystemExit(f"Missing CA bundle: {CERT_PEM}")
    shutil.copy2(CERT_PEM, OUT_CERT)
    print(f"Copied cert.pem ({OUT_CERT.stat().st_size / 1024:.1f} KiB)")

    # 3. Pack pure JS rea-agents v7.2.0 + bridge + plugin docs
    tmp_tar = OUT_TAR.with_suffix(".tmp.tar.gz")
    if tmp_tar.exists():
        tmp_tar.unlink()

    plugin_docs = []
    file_count = 0
    print(f"Packing {OUT_TAR} ...")
    with tarfile.open(tmp_tar, "w:gz", format=tarfile.GNU_FORMAT, compresslevel=6) as tf:
        rea_count = 0
        for item in REA_INCLUDE_ROOTS:
            root = REA_SRC / item
            if not root.exists():
                continue
            if root.is_file():
                rel = f"usr/lib/node_modules/rea-agents/{item}"
                add_bytes(tf, rel, root.read_bytes(), mode=0o644)
                rea_count += 1
                file_count += 1
                continue
            for dirpath, dirnames, filenames in os.walk(root, followlinks=False):
                dp = pathlib.Path(dirpath)
                rel_dir = "/" + dp.relative_to(REA_SRC).as_posix()
                if should_skip(rel_dir):
                    dirnames[:] = []
                    continue
                dirnames[:] = [d for d in sorted(dirnames) if not should_skip(rel_dir + "/" + d)]
                for fn in sorted(filenames):
                    fp = dp / fn
                    if fp.is_symlink():
                        continue
                    rel_file = "/" + fp.relative_to(REA_SRC).as_posix()
                    if should_skip(rel_file):
                        continue
                    arc = "usr/lib/node_modules/rea-agents" + rel_file
                    mode = 0o755 if fn in ("rea.mjs", "pty.node") or fn.endswith(".node") else 0o644
                    with open(fp, "rb") as f:
                        st = os.fstat(f.fileno())
                        ti = tarfile.TarInfo(arc)
                        ti.size = st.st_size
                        ti.mode = mode
                        ti.mtime = 0
                        tf.addfile(ti, f)
                    rea_count += 1
                    file_count += 1
        print(f"  added {rea_count} rea-agents files")

        add_bytes(tf, "usr/share/rea-bridge/rea-bridge.mjs", BRIDGE_SRC.read_bytes(), mode=0o755)
        file_count += 1

        if PLUGIN_ZIP.exists():
            with zipfile.ZipFile(PLUGIN_ZIP, "r") as z:
                for info in z.infolist():
                    if info.is_dir():
                        continue
                    content = z.read(info.filename)
                    arc = f"usr/share/rea-chatgpt-plugin/{info.filename}"
                    add_bytes(tf, arc, content, mode=0o644)
                    file_count += 1
                    if info.filename.endswith((".md", ".json", ".yaml")):
                        try:
                            text = content.decode("utf-8")
                            plugin_docs.append({
                                "path": info.filename,
                                "name": pathlib.Path(info.filename).name,
                                "size": len(content),
                                "content": text[:16000],
                                "truncated": len(text) > 16000,
                            })
                        except UnicodeDecodeError:
                            pass
            print(f"  added {len(plugin_docs)} plugin docs from {PLUGIN_ZIP.name}")

    shutil.move(str(tmp_tar), str(OUT_TAR))
    OUT_PLUGIN_JS.write_text(
        "window.__REA_PLUGIN_DOCS__=" + json.dumps(plugin_docs) + ";\n",
        encoding="utf-8",
    )
    print(f"DONE: {OUT_TAR} ({OUT_TAR.stat().st_size / 1024 / 1024:.2f} MiB), {file_count} files")
    print(f"DONE: {OUT_PLUGIN_JS} ({OUT_PLUGIN_JS.stat().st_size / 1024:.1f} KiB)")


if __name__ == "__main__":
    main()
