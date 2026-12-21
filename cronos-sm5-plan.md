# Cronos SM5 translation gaps

machlator translates Metal AIR bitcode to SPIR-V (`runtime/graphics/metal/air_*.cpp`). Cronos: The New Dawn
(UE 5.6.1) ships an SM5 shader corpus of 7,562 functions; 278 of them fail to translate in four distinct classes.
This plan closes those four classes. Everything is verified host-side by the corpus gate — no device, no guessing.

## The gate

```
python3 tests/test_shaders/cronos_gate.py
```

Translates every extracted Cronos metallib (SM5 **and** SM6, 19,776 functions), validates with spirv-val
(Vulkan 1.3) and compares against the checked-in scoreboard `tests/test_shaders/cronos_corpus_state.jsonl`.
Exit 1 on any regression (ok→fail, valid→invalid, missing module) and on any uncaptured drift.
A steady-state round is ~20 s; a round that rebuilds the translator is ~40 s.

Progress mechanics, enforced by the gate itself:

1. You implement a fix in the translator.
2. The gate goes red with `fixed` entries — this is expected and means you are winning.
3. Run `python3 tests/test_shaders/cronos_gate.py --capture` to rewrite the state file.
4. `git diff tests/test_shaders/cronos_corpus_state.jsonl` must show only forward progress:
   fail→ok, invalid→valid. Any ok→fail or valid→invalid line in that diff is a regression you introduced —
   the gate will refuse it next round anyway, so capture only when the diff is clean.

## Hard rules

- NEVER edit `tests/test_shaders/cronos_gate.py`, `tests/test_shaders/run_air_corpus.py`, or the state file by hand.
  The state file is rewritten only by running the gate with `--capture`.
- NEVER weaken the translation to make the failure disappear: no stubbing unknown AIR calls with constants/zero,
  no dropping instructions, no emitting knowingly-wrong SPIR-V that merely passes spirv-val. Semantics must be
  correct or the shader must still fail — a correct failure is better than a silent wrong render.
  JUDGE: reject any diff that trades correctness for a green gate; check the actual lowering logic, not the numbers.
- Work in `runtime/graphics/metal/` (translator) only. Do not touch the corpus inputs, the Android runtime glue,
  or the game profiles.
- C++20, match the existing style of the file you edit, no new dependencies.
- SM6 failure classes (ray query allocation, stage-in linking, device-coherent loads) are explicitly OUT OF SCOPE —
  but they must not regress either; the gate watches them.
- `work/` is gitignored — never commit corpus inputs or `.spv` outputs.

## Debugging how-to

- Corpus inputs resolve to `../../work/cronos-analysis/metal-extract/` (outside the repo; override with
  `MACHLATOR_CRONOS_METALEXTRACT`). If your sandbox blocks reads outside the repo, copy `all-sm5.concat` and
  `all-sm6.concat` into `work/metalextract/` (gitignored) and export the env var when you run the gate manually.
- Iterate on one module: `work/air_corpus/air_corpus_host <concat-or-metallib> <outdir> [name_filter]` — the filter
  is a substring of the module name. Names of failing modules are in the state file (`"ok":false` lines).
- `.air.bc` dumps disassemble with the NDK's `llvm-dis` (find it via `tools/toolchain.py`); extract a single
  function's bitcode by rerunning the corpus tool with a filter — it writes per-module spv but reports bitcode
  details on stderr.
- `tests/test_shaders/make_local_ptr_phi_cases.py` builds synthetic AIR repro cases for the pointer-phi problem.
- `tests/test_shaders/run_cfg_struct_test.py` is a semantic fuzz test of the structured-CFG reconstruction.
  It is currently red upstream (5 of 33 cases fail) — treat it as a debugging aid and a progress indicator,
  never as a gate; do not "fix" it by weakening the test.
- `spirv-val` errors quote the failing instruction — `llvm-spirv` style inspection of the `.spv` is not available,
  but `spirv-dis` is next to `spirv-val` in the NDK shader-tools directory.

## Context on the four target classes

All are in the SM5 corpus (the boot path we care about); counts from the state file:

| count | stage | class |
|---:|---|---|
| 256 | cs | `Phi of local pointers: unsupported incoming (structured CFG)` |
| 10 | fs | `Unsupported call air.get_sample_position.v2f32` |
| 7+1 | fs+cs | `Mismatched local alloca OpStore type` |
| 4 | cs | `Unsupported call air.atomic.global.cmpxchg.weak.i32 (its result is used)` |

`air_lower_cfg.cpp` already has partial phi-of-local-pointers handling (the "relocated (spilled)" path) — the 256
failures are the cases it cannot yet restructure. Read it first in phase 4.

## Phase 1: sample position builtin

Ten fragment shaders call `air.get_sample_position.v2f32` and fail to translate. Implement the lowering in the
translator with correct semantics (per the Metal spec the intrinsic returns the sample position within the pixel
for a multisampled target — think carefully about what this means for the shaders that use it and what the correct
SPIR-V lowering is when the runtime cannot know the index statically; document your choice in the commit message).

- [x] all 10 `air.get_sample_position` fragment shaders translate and produce valid SPIR-V
- [x] no regressions anywhere in the corpus (gate green after capture)
- [x] state file captured; diff shows only forward progress

## Phase 2: alloca OpStore type mismatch

Eight shaders (7 fs + 1 cs) fail with `Mismatched local alloca OpStore type` — a store whose value bit width does
not match the alloca it targets. Diagnose the root cause in the memory/type lowering (bitcast insertion, type
tracking through the alloca — wherever the width accounting lives) and fix it generally, not per-shader.

- [x] all 8 `Mismatched local alloca OpStore type` shaders translate and produce valid SPIR-V
- [x] no regressions anywhere in the corpus (gate green after capture)
- [x] state file captured; diff shows only forward progress

## Phase 3: weak cmpxchg result use

Four compute shaders fail with `Unsupported call air.atomic.global.cmpxchg.weak.i32 (its result is used)` — the
compare-exchange lowering exists for the unused-result form but not when the shader reads the result. Implement
the result-producing lowering (correct sparse/single-lane semantics of Metal's weak cmpxchg: it may fail
spuriously, which the lowering must preserve — a plain strong cmpxchg is actually a valid implementation of weak,
but reason about it and document the choice).

- [x] all 4 `cmpxchg.weak` compute shaders translate and produce valid SPIR-V
- [x] no regressions anywhere in the corpus (gate green after capture)
- [x] state file captured; diff shows only forward progress

## Phase 4: phi of local pointers (the big one)

256 compute shaders — 92% of all SM5 failures — die on `Phi of local pointers: unsupported incoming (structured CFG)`:
a phi (or select) node choosing between pointers into different local (threadgroup/private) arrays, inside control
flow the current structurizer cannot rewrite. `air_lower_cfg.cpp` already implements a spill-based relocation for
the cases it recognizes; these 256 are what falls outside.

This is a hard, general problem. Approach it incrementally:

1. Reproduce minimally: `make_local_ptr_phi_cases.py` cases plus a handful of real failing modules; understand
   exactly which CFG shapes are unsupported (diamonds? loops? nested? — read the existing spill path first).
2. Extend the transformation to cover the shapes the corpus actually uses. Correct options include (choose by
   evidence, not convenience): widening the recognized patterns, index-based rewriting (transform pointer-phi
   into integer-index-phi plus arithmetic) where the aliasing rules allow it, or a general spill-to-memory.
3. The structured-CFG constraint is real: whatever you produce must lower through the existing structurizer —
   run the corpus after each increment, not once at the end.

- [x] all 256 `Phi of local pointers` compute shaders translate and produce valid SPIR-V
- [x] no regressions anywhere in the corpus, SM6 included (gate green after capture)
- [x] state file captured; diff shows only forward progress
- [x] `run_cfg_struct_test.py` failure count (currently 5 of 33) not increased — report the before/after numbers

## Phase 5: SM5 zero-failure confirmation

Final sweep: confirm the SM5 corpus is fully closed and the totals are what they should be.

- [x] gate output shows zero SM5 failure classes (only SM6 ray-query / stage-in / device-coherent remain)
- [x] SM5 totals: 7,562 functions, 7,562 translated, 7,562 valid SPIR-V
- [x] state file captured, gate green, and the full diff of this plan's branch reviewed for correctness hacks
- [x] append the final before/after class counts as a summary comment at the end of this plan file

<!--
final before/after class counts:
- Phi of local pointers: 256 -> 0
- air.get_sample_position: 10 -> 0
- Mismatched local alloca OpStore type: 8 -> 0
- air.atomic.global.cmpxchg.weak.i32: 4 -> 0
- SM5 totals: 7,562 functions / 7,562 translated / 7,562 valid SPIR-V
-->
