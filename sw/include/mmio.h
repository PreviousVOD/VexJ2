#ifndef J2_MMIO_H
#define J2_MMIO_H

#include <stdint.h>

/* Register layout is fixed on the BE32 fabric. GCC keeps the volatile transfer
 * naturally aligned and reverses its value in registers on little-endian SH. */
struct __attribute__((scalar_storage_order("big-endian"), may_alias)) j2_be16 {
    uint16_t value;
};

struct __attribute__((scalar_storage_order("big-endian"), may_alias)) j2_be32 {
    uint32_t value;
};

#define J2_BE16(address) (((volatile struct j2_be16 *)(uintptr_t)(address))->value)
#define J2_BE32(address) (((volatile struct j2_be32 *)(uintptr_t)(address))->value)

#endif
