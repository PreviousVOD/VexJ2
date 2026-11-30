#ifndef J2_SYSTEM_INFO_H
#define J2_SYSTEM_INFO_H

#include <stdint.h>

#include "j2_mmio.h"
#include "j2_system_info_regs.h"

static inline uint32_t system_info(void) {
    return J2_LE32(J2_SYSTEM_INFO_ADDRESS);
}

static inline unsigned system_core_id(void) {
    return system_info() & J2_SYSTEM_INFO_CORE_ID_MASK;
}

static inline unsigned system_core_count(void) {
    return system_info() >> J2_SYSTEM_INFO_CORE_COUNT_SHIFT;
}

#endif
