#ifndef J2_MMIO_H
#define J2_MMIO_H

#include <stdint.h>

/* Register layout is fixed on the little-endian fabric. GCC keeps the volatile transfer
 * naturally aligned and reverses its value in registers on big-endian SH. */
struct __attribute__((scalar_storage_order("little-endian"), may_alias)) j2_le16 {
    uint16_t value;
};

struct __attribute__((scalar_storage_order("little-endian"), may_alias)) j2_le32 {
    uint32_t value;
};

/* Offsets are in bytes, including when base is a pointer. */
#define J2_REG8(base, offset)  (*(volatile uint8_t *)((uintptr_t)(base) + (offset)))
#define J2_REG16(base, offset) (((volatile struct j2_le16 *)((uintptr_t)(base) + (offset)))->value)
#define J2_LE32(address)       (((volatile struct j2_le32 *)(uintptr_t)(address))->value)

#endif
