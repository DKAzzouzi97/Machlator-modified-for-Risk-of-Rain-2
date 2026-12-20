#!/usr/bin/env python3
"""Contract test for the Cronos SM5 weak compare-exchange result use.

The four shaders listed here failed with "Unsupported call air.atomic.global.cmpxchg.weak.i32 (its result is used)".
They must translate and validate.
"""
import os
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import run_air_corpus as corpus  # noqa: E402

ROOT = corpus.ROOT
EXTRACT = (
    Path(os.environ["MACHLATOR_CRONOS_METALEXTRACT"]) if os.environ.get("MACHLATOR_CRONOS_METALEXTRACT")
    else ROOT.parents[1] / "work" / "cronos-analysis" / "metal-extract"
)
SHADERS = [
    "1779_Main_00001265_7974fe77_cs_a021611d814e1b05",
    "1780_Main_00001363_13e5fbea_cs_5d1b804fe02e63c3",
    "2445_Main_00001248_21fad6d4_cs_e69e9953dffe3b11",
    "3971_Main_00001214_94f4ba61_cs_13f17b16b6b73598",
]


def main():
    src = EXTRACT / "all-sm5.concat"
    if not src.exists():
        print(f"missing corpus input: {src}", file=sys.stderr)
        return 2
    exe = corpus.build()
    out_dir = corpus.WORK / "cmpxchg_weak_contract"
    out_dir.mkdir(parents=True, exist_ok=True)
    val = corpus.find_spirv_val()
    if not val:
        print("spirv-val not found; the contract requires validation, refusing to run half-blind", file=sys.stderr)
        return 2
    bad = []
    for name in SHADERS:
        spv = out_dir / f"{name}.spv"
        spv.unlink(missing_ok=True)
        res = subprocess.run([str(exe), str(src), str(out_dir), name], capture_output=True, text=True)
        if res.returncode != 0:
            bad.append(f"{name}: corpus host exited {res.returncode}: {res.stderr[-300:]}")
            continue
        line = next((x for x in res.stdout.splitlines() if x.startswith(name + "\t")), "")
        if not line:
            bad.append(f"{name}: no corpus result")
            continue
        parts = line.split("\t")
        if len(parts) < 4 or parts[2] != "ok":
            reason = parts[3] if len(parts) >= 4 else "malformed corpus result"
            bad.append(f"{name}: {reason}")
            continue
        if not spv.exists():
            bad.append(f"{name}: translation reported ok but {spv.name} is missing")
            continue
        chk = subprocess.run([str(val), "--target-env", "vulkan1.3", str(spv)], capture_output=True, text=True)
        if chk.returncode != 0:
            bad.append(f"{name}: invalid SPIR-V: {chk.stderr.strip() or chk.stdout.strip()}")
    if bad:
        print("weak cmpxchg contract failures:")
        for x in bad:
            print(" ", x)
        return 1
    print(f"weak cmpxchg contract: {len(SHADERS)} shaders translate and validate")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
