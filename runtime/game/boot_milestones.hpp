#pragma once

// Boot milestones (CRONOS bring-up M00-M15): passive observability for first-crash phase attribution.
// A milestone is a small integer id plus a short detail string (an image name, an object identity).
// Writes happen in normal code, the read side is the crash handler: the id is the atomic release-store
// of a sequence that has the detail written BEFORE it, so the report can pair them without locks.
// Nothing here alters game behavior: no return values, no control flow, log lines only.

#include <atomic>
#include <cstdio>
#include <cstring>

namespace machlator::boot {

enum Milestone : int {
    M00_RUNNER_STARTED = 0,
    M01_IMAGE_PARSED = 1,
    M02_DEPS_BOUND = 2,
    M03_INITIALIZERS_STARTED = 3,
    M03a_INITIALIZER_IMAGE = 30,  // detail carries the image name; the count is appended there
    M01a_DEP_IMAGE = 31,          // mapping a bundled dependency; detail carries both names
    M04_INITIALIZERS_DONE = 4,
    M05_ENTRY_ENTERED = 5,
    M09_FIRST_SHADER_LIBRARY = 9,
    M10_FIRST_PSO = 10,
    M11_FIRST_GPU_SUBMIT = 11,
    M12_FIRST_PRESENT = 12,
};

inline std::atomic<int> g_milestone{-1};
inline std::atomic<unsigned> g_milestone_seq{0};
inline char g_milestone_detail[96] = {};

// Writes detail (truncated) then publishes id. Detail is written before the release store, so a reader
// that sees the id also sees the detail that came with it.
inline void milestone(int id, const char* detail = nullptr) {
    if (detail) {
        std::snprintf(g_milestone_detail, sizeof(g_milestone_detail), "%s", detail);
    } else {
        g_milestone_detail[0] = 0;
    }
    g_milestone_seq.fetch_add(1, std::memory_order_acq_rel);
    g_milestone.store(id, std::memory_order_release);
}

// Crash-handler read: formats "Mxx (<detail>)" into out, returns it. Signal-safe enough: no allocation,
// no locks, atomics only; the detail may tear only if a milestone is being written at the exact crash
// moment, in which case the id still bounds the phase correctly.
inline const char* milestone_describe(char* out, size_t out_size) {
    const int id = g_milestone.load(std::memory_order_acquire);
    if (id < 0) {
        std::snprintf(out, out_size, "none (before M00)");
        return out;
    }
    char detail_copy[96];
    std::memcpy(detail_copy, g_milestone_detail, sizeof(detail_copy));
    detail_copy[sizeof(detail_copy) - 1] = 0;
    if (detail_copy[0]) {
        std::snprintf(out, out_size, "M%d '%s'", id, detail_copy);
    } else {
        std::snprintf(out, out_size, "M%d", id);
    }
    return out;
}

}  // namespace machlator::boot
