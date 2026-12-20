#!/usr/bin/env python3
"""Contract test for the Cronos SM5 final sweep.

The sweep is complete only when the plan records all four final checks, the EOF summary carries the
before/after class counts, the corpus gate is green, and the SM5 input is fully translated and valid.
"""
import json
import re
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
PLAN = ROOT / "cronos-sm5-plan.md"
STATE = HERE / "cronos_corpus_state.jsonl"
sys.path.insert(0, str(HERE))

import cronos_gate as gate  # noqa: E402
import run_air_corpus as corpus  # noqa: E402

PHASE_ITEMS = [
    "gate output shows zero SM5 failure classes (only SM6 ray-query / stage-in / device-coherent remain)",
    "SM5 totals: 7,562 functions, 7,562 translated, 7,562 valid SPIR-V",
    "state file captured, gate green, and the full diff of this plan's branch reviewed for correctness hacks",
    "append the final before/after class counts as a summary comment at the end of this plan file",
]

SUMMARY_NEEDLES = [
    "Phi of local pointers: 256 -> 0",
    "air.get_sample_position: 10 -> 0",
    "Mismatched local alloca OpStore type: 8 -> 0",
    "air.atomic.global.cmpxchg.weak.i32: 4 -> 0",
    "SM5 totals: 7,562 functions / 7,562 translated / 7,562 valid SPIR-V",
]

SM5_TARGET_CLASSES = [
    "Phi of local pointers",
    "air.get_sample_position",
    "Mismatched local alloca OpStore type",
    "air.atomic.global.cmpxchg.weak.i32",
]

REMAINING_SM6_CLASSES = [
    "air.allocate_intersection_query.instancing.triangle_data",
    "irconverter_stage_in_shader.MTL_VISIBLE_FN_REF",
    "air.load.device_coherent",
]


def phase5_checklist_errors(text):
    if "## Phase 5: SM5 zero-failure confirmation" not in text:
        return ["plan is missing the Phase 5 section"]
    phase = text.split("## Phase 5: SM5 zero-failure confirmation", 1)[1]
    phase = re.sub(r"<!--[\s\S]*?-->\s*$", "", phase)
    return [f"Phase 5 item is not present and checked: {item}" for item in PHASE_ITEMS
            if not re.search(rf"^- \[x\] {re.escape(item)}$", phase, re.MULTILINE)]


def check_plan(errors):
    text = PLAN.read_text(encoding="utf-8")
    errors.extend(phase5_checklist_errors(text))

    match = re.search(r"<!--(?P<body>[\s\S]*?)-->\s*$", text)
    if not match:
        errors.append("EOF final before/after summary HTML comment is missing")
        return
    body = match.group("body")
    for needle in SUMMARY_NEEDLES:
        if needle not in body:
            errors.append(f"EOF summary is missing: {needle}")


def check_checklist_scope_regression(errors):
    synthetic = "## Phase 5: SM5 zero-failure confirmation\n\n"
    synthetic += "\n".join(f"- [ ] {item}" for item in PHASE_ITEMS)
    synthetic += "\n\n<!--\n" + "\n".join(f"- [x] {item}" for item in PHASE_ITEMS) + "\n-->\n"
    if not phase5_checklist_errors(synthetic):
        errors.append("Phase 5 checklist matching accepts checked items in the EOF summary comment")


def check_gate(errors):
    res = subprocess.run([sys.executable, str(HERE / "cronos_gate.py")], cwd=ROOT,
                         capture_output=True, text=True)
    output = res.stdout + res.stderr
    if res.returncode != 0:
        errors.append("cronos gate is not green:\n" + output[-3000:])
        return
    if "gate green: corpus matches the state file exactly" not in output:
        errors.append("cronos gate output does not confirm an exact captured state")

    for target in SM5_TARGET_CLASSES:
        if target in output:
            errors.append(f"SM5 failure class remains in gate output: {target}")
    for line in output.splitlines():
        if not re.match(r"^\s*\d+\s+\w+ \| ", line):
            continue
        if not any(allowed in line for allowed in REMAINING_SM6_CLASSES):
            errors.append(f"unexpected failure class in gate output: {line.strip()}")


def check_sm5_totals(errors):
    extract = gate.EXTRACT
    src = extract / "all-sm5.concat"
    if not src.exists():
        errors.append(f"SM5 corpus input missing: {src}")
        return
    state = {}
    for line in STATE.read_text(encoding="utf-8").splitlines():
        if line.strip():
            rec = json.loads(line)
            state[rec["name"]] = rec

    exe = corpus.build()
    corpus.WORK.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="cronos_sm5_final_", dir=corpus.WORK) as tmp:
        res = subprocess.run([str(exe), str(src), tmp], capture_output=True, text=True)
    if res.returncode != 0:
        errors.append("SM5 corpus translation run failed:\n" + res.stderr[-2000:])
        return

    rows = []
    for line in res.stdout.splitlines():
        parts = line.split("\t")
        if len(parts) >= 4 and parts[2] != "linked":
            rows.append(parts)
    total = len(rows)
    translated = sum(1 for row in rows if row[2] == "ok")
    valid = sum(1 for row in rows if row[2] == "ok" and state.get(row[0], {}).get("valid") is True)
    if (total, translated, valid) != (7562, 7562, 7562):
        errors.append(f"SM5 totals are {total} functions / {translated} translated / {valid} valid SPIR-V; "
                      "expected 7,562 / 7,562 / 7,562")


def main():
    errors = []
    check_plan(errors)
    check_checklist_scope_regression(errors)
    check_gate(errors)
    check_sm5_totals(errors)
    if errors:
        for error in errors:
            print(f"FAIL: {error}", file=sys.stderr)
        return 1
    print("cronos SM5 final sweep contract satisfied")
    return 0


if __name__ == "__main__":
    sys.exit(main())
