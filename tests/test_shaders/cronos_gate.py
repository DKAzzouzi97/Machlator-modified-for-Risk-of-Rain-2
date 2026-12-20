#!/usr/bin/env python3
"""Cronos shader corpus gate: translate every extracted Cronos metallib (SM5 + SM6) and compare with the checked-in
state file. This is the objective progress/regression scoreboard for the SM5 translation-gap work.

Usage:
  python3 tests/test_shaders/cronos_gate.py            # check: exit 1 on regression or uncaptured drift, 0 when exact
  python3 tests/test_shaders/cronos_gate.py --capture  # rewrite the state file from the current reality

Check-mode rules:
  REGRESSION (exit 1)  a module that translated before now fails, or was valid SPIR-V and now is not, or is gone
  DRIFT      (exit 1)  a module newly fixed or appeared but the state file does not say so yet
                       -> capture the progress with --capture and review the diff before committing
  Any new failure class, any count change: same treatment. The state file is the scoreboard and must stay exact.

Inputs (never written, only read): the metallib concatenations produced by the Cronos DMG analysis. Resolution order:
  $MACHLATOR_CRONOS_METALEXTRACT, then <repo>/../../work/cronos-analysis/metal-extract (the cyberpunk-odin3 layout).
The state file is tests/test_shaders/cronos_corpus_state.jsonl: one JSON object per line, sorted by module name,
so git diffs of it read line by line. spirv-val validates Vulkan 1.3 (the runtime's API version); modules whose
SHA-1 is unchanged from the state file are known-valid and skipped, so a round is usually well under a minute.
"""
import argparse
import concurrent.futures
import hashlib
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import run_air_corpus as corpus  # noqa: E402

ROOT = corpus.ROOT
STATE = HERE / "cronos_corpus_state.jsonl"
OUT = corpus.WORK / "cronos_gate"
EXTRACT = (
    Path(os.environ["MACHLATOR_CRONOS_METALEXTRACT"]) if os.environ.get("MACHLATOR_CRONOS_METALEXTRACT")
    else ROOT.parents[1] / "work" / "cronos-analysis" / "metal-extract"
)
INPUTS = {"sm5": "all-sm5.concat", "sm6": "all-sm6.concat"}


def normalize(reason):
    reason = re.sub(r"0x[0-9a-fA-F]+", "X", reason)
    return re.sub(r"\d+", "N", reason)


def run_corpus(exe, tag, src):
    out_dir = OUT / tag
    if out_dir.exists():
        for f in out_dir.glob("*.spv"):
            f.unlink()
    out_dir.mkdir(parents=True, exist_ok=True)
    res = subprocess.run([str(exe), str(src), str(out_dir)], capture_output=True, text=True)
    if res.returncode != 0:
        sys.exit(f"corpus run failed for {src}:\n{res.stderr[-2000:]}")
    mods = {}
    for line in res.stdout.splitlines():
        parts = line.split("\t")
        if len(parts) < 4 or parts[2] == "linked":
            continue
        name, stage, status, reason = parts[0], parts[1], parts[2], parts[3]
        mods[name] = {"stage": stage, "ok": status == "ok",
                      "reason": "" if status == "ok" else normalize(reason), "dir": tag}
    return mods, out_dir


def sha_of(spv):
    return hashlib.sha1(spv.read_bytes()).hexdigest()[:16]


def validate_all(val, mods, prior):
    """spirv-val every translated module; skip those byte-identical to a known-valid state-file entry."""
    todo, skipped = [], 0
    for name, m in mods.items():
        if not m["ok"]:
            continue
        spv = OUT / m["dir"] / f"{name}.spv"
        m["sha"] = sha_of(spv)
        p = prior.get(name)
        if p and p.get("sha") == m["sha"] and p.get("valid"):
            m["valid"] = True
            skipped += 1
        else:
            todo.append((name, spv))
    errs = {}

    def check(item):
        name, spv = item
        r = subprocess.run([str(val), "--target-env", "vulkan1.3", str(spv)], capture_output=True, text=True)
        return name, r.returncode == 0

    with concurrent.futures.ThreadPoolExecutor(max_workers=os.cpu_count() or 4) as pool:
        for name, ok in pool.map(check, todo):
            mods[name]["valid"] = ok
            if not ok:
                errs.setdefault(name, True)
    return len(todo), skipped, len(errs)


def load_state(path):
    mods = {}
    if not path.exists():
        return mods
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line:
            rec = json.loads(line)
            mods[rec["name"]] = rec
    return mods


def write_state(path, mods):
    lines = []
    for name in sorted(mods):
        m = mods[name]
        rec = {"name": name, "stage": m["stage"], "ok": m["ok"]}
        if m["ok"]:
            rec["valid"] = bool(m.get("valid"))
            rec["sha"] = m.get("sha", "")
        else:
            rec["reason"] = m["reason"]
        lines.append(json.dumps(rec, separators=(",", ":"), sort_keys=True))
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def fail_classes(mods):
    counts = {}
    for m in mods.values():
        if not m["ok"]:
            key = f"{m['stage']} | {m['reason']}"
            counts[key] = counts.get(key, 0) + 1
    return counts


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--capture", action="store_true", help="rewrite the state file from the current reality")
    args = ap.parse_args()

    for tag, fname in INPUTS.items():
        if not (EXTRACT / fname).exists():
            sys.exit(f"corpus input missing: {EXTRACT / fname}\n"
                     "set MACHLATOR_CRONOS_METALEXTRACT to the metal-extract directory")
    val = corpus.find_spirv_val()
    if not val:
        sys.exit("spirv-val not found; the gate requires validation, refusing to run half-blind")
    exe = corpus.build()

    t0 = time.time()
    mods = {}
    for tag, fname in INPUTS.items():
        part, _ = run_corpus(exe, tag, EXTRACT / fname)
        for name, m in part.items():
            if name in mods:
                sys.exit(f"module name collision across inputs: {name}")
            mods[name] = m
    t_tr = time.time() - t0

    prior = load_state(STATE)
    n_val, n_skip, n_bad = validate_all(val, mods, prior)
    ok = sum(1 for m in mods.values() if m["ok"])
    valid = sum(1 for m in mods.values() if m.get("valid"))
    print(f"cronos corpus: {len(mods)} functions, {ok} translated, {valid} valid SPIR-V "
          f"({t_tr:.0f}s translate, {n_val} validated + {n_skip} unchanged-known-valid, {n_bad} invalid)")
    counts = fail_classes(mods)
    if counts:
        print("-- current failure classes --")
        for key, n in sorted(counts.items(), key=lambda kv: -kv[1]):
            print(f"{n:6d} {key}")

    if args.capture:
        write_state(STATE, mods)
        print(f"state captured: {len(mods)} modules -> {STATE}")
        return 0

    if not prior:
        print(f"no state file at {STATE}; run with --capture to create the baseline", file=sys.stderr)
        return 1

    regress, fixed, missing, new = [], [], [], []
    for name, p in prior.items():
        m = mods.get(name)
        if m is None:
            missing.append(name)
            continue
        if p["ok"] and not m["ok"]:
            regress.append(f"{name}: was ok, now fails: {m['reason'][:140]}")
        elif p.get("valid") and m["ok"] and not m.get("valid"):
            regress.append(f"{name}: SPIR-V was valid, now invalid")
        elif not p["ok"] and m["ok"]:
            fixed.append(name)
    for name in mods:
        if name not in prior:
            new.append(name)

    if fixed:
        print(f"-- {len(fixed)} fixed since the state file (capture them with --capture, review the diff) --")
        for n in fixed[:10]:
            print(f"   fixed {n}")
        if len(fixed) > 10:
            print(f"   ... {len(fixed) - 10} more")
    if new:
        print(f"-- {len(new)} modules not in the state file --")
    if missing:
        print(f"-- {len(missing)} state-file modules no longer produced --", file=sys.stderr)
    if regress:
        print(f"-- {len(regress)} REGRESSIONS --", file=sys.stderr)
        for r in regress[:15]:
            print(f"   REGRESSION {r}", file=sys.stderr)
        if len(regress) > 15:
            print(f"   ... {len(regress) - 15} more", file=sys.stderr)

    problems = len(regress) + len(missing) + len(fixed) + len(new)
    if problems:
        if not regress and not missing:
            print("drift only: capture the progress (tests/test_shaders/cronos_gate.py --capture) "
                  "and review the state diff before committing")
        return 1
    print("gate green: corpus matches the state file exactly")
    return 0


if __name__ == "__main__":
    sys.exit(main())
