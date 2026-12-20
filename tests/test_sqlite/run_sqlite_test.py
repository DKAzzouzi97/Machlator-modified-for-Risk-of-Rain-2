#!/usr/bin/env python3
"""SQLite as macOS's /usr/lib/libsqlite3.dylib (runtime/third_party/sqlite3, darwin_crt.cpp, darwin_sysctl_env.cpp).
Checks that dlopen knows the library's names and that the APK build makes libmlr_sqlite3.so, then runs a static x86_64
Android executable (SQLite and darwin_crt.cpp's registration) directly on Linux (or WSL). With a built APK library
(work/apk_build/lib/arm64-v8a/libmlr_sqlite3.so), also checks that it exports every listed function."""

from __future__ import annotations

import re
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
TEST_DIR = Path(__file__).resolve().parent
WORK = ROOT / "work" / "sqlite_test"
SO = ROOT / "work" / "apk_build" / "lib" / "arm64-v8a" / "libmlr_sqlite3.so"
sys.path.insert(0, str(ROOT / "tools"))
import toolchain  # noqa: E402


def main() -> int:
    rt = ROOT / "runtime"
    env = (rt / "darwin" / "darwin_sysctl_env.cpp").read_text(encoding="utf-8")
    crt = (rt / "darwin" / "darwin_crt.cpp").read_text(encoding="utf-8")
    build = (ROOT / "tools" / "build_apk.py").read_text(encoding="utf-8")
    problems = []
    if '"libsqlite3.dylib"' not in env:
        problems.append("dlopen does not take libsqlite3.dylib for the runtime's (darwin_sysctl_env.cpp)")
    if 'dlopen("libmlr_sqlite3.so"' not in crt or "darwin_register_sqlite(" not in crt:
        problems.append("darwin_crt.cpp does not register libmlr_sqlite3.so")
    if "build_sqlite(" not in build:
        problems.append("tools/build_apk.py does not build libmlr_sqlite3.so")
    if problems:
        for p in problems:
            print("FAIL", p)
        return 1
    print("PASS libsqlite3.dylib is known to dlopen, registered by darwin_crt.cpp and built by build_apk.py")
    tc = toolchain.find()
    WORK.mkdir(parents=True, exist_ok=True)
    sq = rt / "third_party" / "sqlite3"
    obj = WORK / "sqlite3.o"
    if not obj.exists() or obj.stat().st_mtime < (sq / "sqlite3.c").stat().st_mtime:
        subprocess.run([str(c) for c in (tc.ndk_tool("clang"), "--target=x86_64-linux-android34", "-O1", "-w", "-c",
                                         "-include", sq / "mlr_sqlite_config.h", sq / "sqlite3.c", "-o", obj)], check=True)
    exe = WORK / "sqlite_test"
    r = subprocess.run([str(c) for c in (
        tc.ndk_tool("clang++"), "--target=x86_64-linux-android34", "-std=c++20", "-O1", "-g", "-w", "-static",
        "-Wl,--unresolved-symbols=ignore-all", "-I", rt, "-include", sq / "mlr_sqlite_config.h",
        TEST_DIR / "sqlite_test.cpp", rt / "darwin" / "darwin_crt.cpp", obj, "-o", exe)])
    if r.returncode != 0:
        print("FAIL build")
        return 1
    with tempfile.TemporaryDirectory() as d:
        cmd = [str(exe), d] if sys.platform != "win32" else ["wsl", "-e", str(exe), "/tmp"]
        rc = subprocess.run(cmd).returncode
    if rc == 0 and SO.is_file():
        names = re.findall(r"MLR_SQLITE_FN\((\w+)\)", (rt / "darwin" / "sqlite_exports.inc").read_text(encoding="utf-8"))
        nm = subprocess.run([str(tc.ndk_tool("llvm-nm")), "-D", "--defined-only", str(SO)], capture_output=True,
                            text=True, check=True).stdout
        exported = set(re.findall(r"\sT\s(\w+)$", nm, re.M))
        missing = [n for n in names if n not in exported]
        print(("FAIL" if missing else "PASS"), f"{SO.name} exports {len(names) - len(missing)} of {len(names)} listed "
              f"functions" + (f"; missing: {', '.join(missing[:10])}" if missing else ""))
        rc = 1 if missing else 0
    print("SQLite test:", "PASS" if rc == 0 else f"FAIL (exit code {rc})")
    return rc


if __name__ == "__main__":
    raise SystemExit(main())
