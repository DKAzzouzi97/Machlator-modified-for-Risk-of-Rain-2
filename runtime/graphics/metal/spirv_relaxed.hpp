#pragma once

#include <cstdint>
#include <vector>

namespace machlator::gfx::metal {

// Experiment P3 (docs/optimization-audit-4.md), marker file machlator_relaxed_precision since 0.1.195: a pass over a
// finished SPIR-V module that decorates 32-bit float ALU results with RelaxedPrecision, so Turnip computes them in
// fp16 (tu_shader.cc: mediump_16bit_alu). A result stays full precision when it can reach, through any chain of
// instructions or Function variables, something where half precision changes behaviour rather than only colour:
// image coordinates / LOD / Dref (every image operand except the texel of OpImageWrite), conversions to integers and
// bitcasts, comparisons and NaN tests, derivatives, atomics, function calls and returns, stores to built-in outputs
// (FragDepth...) and to buffer / workgroup memory, and any instruction the pass does not know. Only fragment and
// compute modules are worth it: vertex outputs feed coordinates in the next stage, the caller skips them.
// A result also stays full precision when it is computed from a value fp16 does not hold (forward rule, 2026-11-28,
// docs/optimization-audit-7.md, 1.1): an integer converted to float (pixel / thread coordinates, indices),
// gl_FragCoord, or a constant above 2048 or below fp16's smallest normal 2^-14.
struct RelaxStats {
    uint32_t candidates = 0;  // float ALU results of a kind the pass can relax
    uint32_t relaxed = 0;     // of them decorated
    uint32_t kept_range = 0;  // of them left 32-bit by the forward value-range rule alone
};

// Returns false (module untouched) when the module does not parse as expected.
bool relax_precision_spirv(std::vector<uint32_t>& words, RelaxStats* stats);

struct MetallibFunction;

// Marker machlator_relaxed_precision (game/game_runner.cpp), before the first shader is translated. `filter`: words of
// the file. Empty = every fragment and compute shader; "fs" / "cs" = that stage only; anything else = shader tags or
// tag prefixes ("fs:7249", "cs:9e8b1960c266"), several separated by spaces or lines.
void set_relaxed_precision(bool on, const char* filter);

// Is this function one of those it is on for? Then the module the driver gets is not the one in the disk cache.
bool relaxed_precision_applies(const MetallibFunction& fn);

// Called by translate_air_to_spirv on the SPIR-V it returns (cached or new; the disk cache keeps the unrelaxed form,
// so switching the experiment on or off translates nothing again).
void maybe_relax_precision(const MetallibFunction& fn, std::vector<uint32_t>& spirv);


// OdinPunk P28 (cyport_sg_fence_drop, measured on Adreno 830 + Turnip in Cyberpunk 2077): the lowering of
// air.simdgroup.barrier(mem_threadgroup) emits OpMemoryBarrier(Subgroup, WorkgroupMemory | ordering) for every one,
// up to 137 per compute shader, and ir3 turns each into fence.r.w. Inside one wave ir3 already keeps shared loads
// and stores in program order (ldl/stl barrier_class SHARED_R/W conflicts, ir3_sched add_barrier_deps), and Mesa
// relies on the same for TCS patch barriers, so the fence orders nothing the hardware would not. The pass drops
// exactly those barriers: Subgroup scope, no memory class but WorkgroupMemory, ordering bits only. Device/Workgroup
// scope and image/buffer fences stay. It is an ir3 argument, so the runner turns it on for Turnip only;
// MACHLATOR_SG_FENCE_DROP=0/1 overrides whatever was set (experiments on other drivers).
void set_sg_fence_drop(bool on);

// Post-translation pass applied next to maybe_relax_precision; the disk cache keeps the module with the fences, so
// switching the experiment translates nothing again.
void maybe_drop_subgroup_shared_fences(const MetallibFunction& fn, std::vector<uint32_t>& spirv);

// OdinPunk P14 (cyport_fence_merge, release-validated on Adreno 830 + Turnip in Cyberpunk 2077): air.fence_texture
// becomes OpMemoryBarrier(Device, ImageMemory | AcquireRelease) and ir3 lowers each to fence.g.w + ccinv. A second
// such barrier in the same block, with no image write / atomic / call / other barrier since the first, orders nothing
// the first did not, so the pass drops it. An ir3 argument like sg_fence_drop, so the runner turns it on for Turnip
// only; MACHLATOR_FENCE_MERGE=0/1 overrides whatever was set.
void set_fence_merge(bool on);

// Post-translation pass applied next to maybe_drop_subgroup_shared_fences; the disk cache keeps the module with every
// fence, so switching the experiment translates nothing again.
void maybe_merge_image_fences(const MetallibFunction& fn, std::vector<uint32_t>& spirv);

}  // namespace machlator::gfx::metal
