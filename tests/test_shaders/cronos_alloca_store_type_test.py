#!/usr/bin/env python3
"""Contract test for the Cronos SM5 local-alloca store type mismatch.

The eight shaders listed here failed with "Mismatched local alloca OpStore type". They must translate and validate.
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
    "2369_Main_000073d3_939191ad_cs_651403a464a7fab9",
    "3974_Main_00000a06_2a31caac_fs_71d8710e497c3e3e",
    "3983_Main_00000b32_0f44abbb_fs_2d8d9c1a84b584ef",
    "3995_Main_00000a6a_496c7d47_fs_be9d9ab04925441f",
    "4000_Main_000007a6_b3691d14_fs_aeb30a2f3021d3de",
    "4006_Main_000009a2_27f7bc1d_fs_ebcb92db1aae9774",
    "4010_Main_0000093e_229d43fe_fs_8c45437171f98512",
    "4022_Main_00000ace_ba6eb594_fs_2c92d71ab7458d75",
]


def main():
    src = EXTRACT / "all-sm5.concat"
    if not src.exists():
        print(f"missing corpus input: {src}", file=sys.stderr)
        return 2
    exe = corpus.build()
    out_dir = corpus.WORK / "alloca_store_type_contract"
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
        spv = out_dir / f"{name}.spv"
        if not spv.exists():
            bad.append(f"{name}: translation reported ok but {spv.name} is missing")
            continue
        chk = subprocess.run([str(val), "--target-env", "vulkan1.3", str(spv)], capture_output=True, text=True)
        if chk.returncode != 0:
            bad.append(f"{name}: invalid SPIR-V: {chk.stderr.strip() or chk.stdout.strip()}")
    if bad:
        print("alloca store type contract failures:")
        for x in bad:
            print(" ", x)
        return 1
    print(f"alloca store type contract: {len(SHADERS)} shaders translate and validate")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
