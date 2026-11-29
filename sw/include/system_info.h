#ifndef J2_SYSTEM_INFO_H
#define J2_SYSTEM_INFO_H

#include <stdint.h>

#include "mmio.h"

#define J2_SYSTEM_INFO_ADDRESS UINT32_C(0xe0000000)

static inline uint32_t system_info(void) {
    return J2_BE32(J2_SYSTEM_INFO_ADDRESS);
}

static inline unsigned system_core_id(void) {
    return system_info() & UINT32_C(0xffff);
}

static inline unsigned system_core_count(void) {
    return system_info() >> 16;
}

#endif
