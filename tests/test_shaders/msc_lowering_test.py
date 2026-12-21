#!/usr/bin/env python3
"""Lowering of forms Metal Shader Converter emits, on small modules written here (LLVM IR text, no game's shader).

- an i64 scratch cell used as two 32-bit lanes (retype_scratch_allocas), written by halves or as a whole;
- a <4 x i64> cell that holds the expected value of a compare-exchange, whose result is used;
- air.get_sample_position;
- repeated texture fences (merge_image_fences_spirv).

Every module must translate and pass spirv-val; the count of the instructions a case is about is checked as well.
"""
import collections
import struct
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parents[1] / "tools"))
import run_air_corpus as corpus  # noqa: E402
import toolchain  # noqa: E402
from local_ptr_phi_contract_test import PRELUDE, wrap_bitcode  # noqa: E402

BUF_META = r'''
!air.kernel = !{!0}
!0 = !{ptr @NAME, !1, !2}
!1 = !{}
!2 = !{!3}
!3 = !{i32 0, !"air.buffer", !"air.location_index", i32 0, i32 1, !"air.read_write", !"air.address_space", i32 1, !"air.arg_type_size", i32 4, !"air.arg_type_align_size", i32 4, !"air.arg_type_name", !"uint", !"air.arg_name", !"b"}
'''

PAIR_BY_HALVES = PRELUDE + r'''
%Pair = type { i32, i32 }
define void @pair_by_halves(ptr addrspace(1) %b) {
entry:
  %cell = alloca i64, align 8
  %a = load i32, ptr addrspace(1) %b, align 4
  store i32 %a, ptr %cell, align 8
  %hi = getelementptr inbounds %Pair, ptr %cell, i64 0, i32 1
  store i32 7, ptr %hi, align 4
  %w = load i64, ptr %cell, align 8
  %s = lshr i64 %w, 32
  %t = trunc i64 %s to i32
  store i32 %t, ptr addrspace(1) %b, align 4
  ret void
}
''' + BUF_META.replace("NAME", "pair_by_halves")

PAIR_AS_WHOLE = PRELUDE + r'''
%Pair = type { i32, float }
define void @pair_as_whole(ptr addrspace(1) %b) {
entry:
  %cell = alloca i64, align 8
  %a = load i32, ptr addrspace(1) %b, align 4
  %z = zext i32 %a to i64
  %m = mul i64 %z, 4294967299
  store i64 %m, ptr %cell, align 8
  %lo = load i32, ptr %cell, align 8
  %hi = getelementptr inbounds %Pair, ptr %cell, i64 0, i32 1
  %h = load i32, ptr %hi, align 4
  %x = xor i32 %lo, %h
  store i32 %x, ptr addrspace(1) %b, align 4
  ret void
}
''' + BUF_META.replace("NAME", "pair_as_whole")

CMPXCHG_USED = PRELUDE + r'''
declare i32 @air.atomic.global.cmpxchg.weak.i32(ptr addrspace(1), ptr, i32, i32, i32, i32, i1)
define void @cmpxchg_used(ptr addrspace(1) %b) {
entry:
  %cell = alloca <4 x i64>, align 32
  store i32 5, ptr %cell, align 32
  %r = call i32 @air.atomic.global.cmpxchg.weak.i32(ptr addrspace(1) %b, ptr %cell, i32 9, i32 0, i32 0, i32 2, i1 true)
  %eq = icmp eq i32 %r, 5
  %v = select i1 %eq, i32 1, i32 2
  %e = getelementptr inbounds i32, ptr addrspace(1) %b, i64 1
  store i32 %v, ptr addrspace(1) %e, align 4
  ret void
}
''' + BUF_META.replace("NAME", "cmpxchg_used")

SAMPLE_POSITION = PRELUDE + r'''
declare <2 x float> @air.get_sample_position.v2f32(i32, i32)
define <4 x float> @sample_position() {
entry:
  %p = call <2 x float> @air.get_sample_position.v2f32(i32 3, i32 0)
  %x = extractelement <2 x float> %p, i64 0
  %c = insertelement <4 x float> <float 0.0, float 0.0, float 0.0, float 1.0>, float %x, i64 0
  ret <4 x float> %c
}
!air.fragment = !{!0}
!0 = !{ptr @sample_position, !1, !3}
!1 = !{!2}
!2 = !{!"air.render_target", i32 0, i32 0, !"air.arg_type_name", !"float4"}
!3 = !{}
'''

FENCES = PRELUDE + r'''
%tex = type opaque
declare void @air.fence_texture_2d(ptr addrspace(1))
declare { <4 x float>, i8 } @air.read_texture_2d.v4f32(ptr addrspace(1), <2 x i32>, i32, i32)
declare void @air.write_texture_2d.v4f32(ptr addrspace(1), <2 x i32>, <4 x float>, i32, i32)
define void @fences(ptr addrspace(1) %t) {
entry:
  call void @air.fence_texture_2d(ptr addrspace(1) %t)
  %r = call { <4 x float>, i8 } @air.read_texture_2d.v4f32(ptr addrspace(1) %t, <2 x i32> zeroinitializer, i32 0, i32 3)
  call void @air.fence_texture_2d(ptr addrspace(1) %t)
  %v = extractvalue { <4 x float>, i8 } %r, 0
  call void @air.write_texture_2d.v4f32(ptr addrspace(1) %t, <2 x i32> zeroinitializer, <4 x float> %v, i32 0, i32 3)
  call void @air.fence_texture_2d(ptr addrspace(1) %t)
  call void @air.fence_texture_2d(ptr addrspace(1) %t)
  %r2 = call { <4 x float>, i8 } @air.read_texture_2d.v4f32(ptr addrspace(1) %t, <2 x i32> <i32 1, i32 1>, i32 0, i32 3)
  %v2 = extractvalue { <4 x float>, i8 } %r2, 0
  call void @air.write_texture_2d.v4f32(ptr addrspace(1) %t, <2 x i32> <i32 2, i32 2>, <4 x float> %v2, i32 0, i32 3)
  ret void
}
!air.kernel = !{!0}
!0 = !{ptr @fences, !1, !2}
!1 = !{}
!2 = !{!3}
!3 = !{i32 0, !"air.texture", !"air.location_index", i32 0, i32 1, !"air.read_write", !"air.arg_type_name", !"texture2d<float, read_write>", !"air.arg_name", !"t"}
'''

# stage, IR, {opcode: how many there must be}
CASES = {
    "pair_by_halves": ("cs", PAIR_BY_HALVES, {}),
    "pair_as_whole": ("cs", PAIR_AS_WHOLE, {}),
    "cmpxchg_used": ("cs", CMPXCHG_USED, {230: 1}),  # OpAtomicCompareExchange
    "sample_position": ("fs", SAMPLE_POSITION, {}),
    "fences": ("cs", FENCES, {225: 2, 99: 2}),  # four OpMemoryBarrier, two of them repeats; both OpImageWrite kept
}


def opcodes(spv: bytes) -> collections.Counter:
    w = struct.unpack(f"<{len(spv) // 4}I", spv)
    n, i = collections.Counter(), 5
    while i < len(w):
        n[w[i] & 0xFFFF] += 1
        i += w[i] >> 16
    return n


def main() -> int:
    llvm_as, val = toolchain.find().ndk_tool("llvm-as"), corpus.find_spirv_val()
    if not llvm_as.exists() or not val:
        print(f"needs llvm-as ({llvm_as}) and spirv-val ({val})", file=sys.stderr)
        return 2
    work = corpus.WORK / "msc_lowering"
    in_dir, out_dir = work / "in", work / "out"
    for d in (in_dir, out_dir):
        d.mkdir(parents=True, exist_ok=True)
        for old in d.iterdir():
            old.unlink()
    names = {}
    for case, (stage, ir, _) in CASES.items():
        name = names[case] = f"0000_{stage}_{case}_{stage}_abcdef0123456789"
        ll, bc = work / f"{case}.ll", work / f"{case}.bc"
        ll.write_text(ir, encoding="utf-8")
        subprocess.run([str(llvm_as), str(ll), "-o", str(bc)], check=True)
        (in_dir / f"{name}.air.bc").write_bytes(wrap_bitcode(bc.read_bytes()))
    res = subprocess.run([str(corpus.build()), str(in_dir), str(out_dir)], capture_output=True, text=True)
    lines = {x.split("\t")[0]: x.split("\t") for x in res.stdout.splitlines() if "\t" in x}
    bad = []
    for case, (_, _, want) in CASES.items():
        parts = lines.get(names[case] + ".air.bc", [])
        if len(parts) < 3 or parts[2] != "ok":
            bad.append(f"{case}: translation failed: {parts[3] if len(parts) > 3 else res.stderr[-300:]}")
            continue
        spv = out_dir / f"{names[case]}.spv"
        chk = subprocess.run([str(val), "--target-env", "vulkan1.3", str(spv)], capture_output=True, text=True)
        if chk.returncode != 0:
            bad.append(f"{case}: invalid SPIR-V: {(chk.stderr or chk.stdout).strip()}")
        have = opcodes(spv.read_bytes())
        for op, n in want.items():
            if have[op] != n:
                bad.append(f"{case}: opcode {op}: {have[op]}, expected {n}")
    for failure in bad:
        print("FAILED", failure)
    print(f"Metal Shader Converter forms: {len(CASES) - len({b.split(':')[0] for b in bad})} of {len(CASES)} cases pass")
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main())
