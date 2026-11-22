#ifndef J2_CORE_CONTROL_H
#define J2_CORE_CONTROL_H

#include <stdint.h>

/* CR bits 0..N-1 request local reset (1 = held). CPU0's vector is fixed at zero.
 * There is no caller access check; software must serialize CR updates.
 * The SoC drains transfers and completes locked RMW before asserting reset.
 * Do not reuse a worker's memory until it has acknowledged shutdown in software.
 * A core that holds itself in reset needs another core to release it. */
#define J2_CORE_CONTROL_CR_OFFSET    UINT32_C(0)
#define J2_CORE_CONTROL_VECTOR(core) (UINT32_C(4) + (uint32_t)(core) * UINT32_C(4))

static inline uint32_t core_control_read(uintptr_t base) {
    return *(volatile uint32_t *)base;
}

static inline void core_control_write(uintptr_t base, uint32_t resets) {
    *(volatile uint32_t *)base = resets;
}

/* Table contains initial PC at +0, initial SP at +4. Program before releasing.
 * The core snapshots the table base at reset exit; VBR still initializes to zero. */
static inline void core_control_vector(uintptr_t base, unsigned core, uintptr_t table) {
    *(volatile uint32_t *)(base + J2_CORE_CONTROL_VECTOR(core)) = (uint32_t)table;
}

#endif
