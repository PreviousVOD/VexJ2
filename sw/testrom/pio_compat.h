#ifndef J2_TESTROM_PIO_COMPAT_H
#define J2_TESTROM_PIO_COMPAT_H

/* Preserve the reference ROM ABI; the native-SoC build uses J2PIO. */
#ifdef J2_NATIVE_PIO
/* App */
#include "j2_pio_regs.h"
#define TESTROM_PIO_BYTES(value) ".byte " value ",0,0,0"
#define TESTROM_PIO_DATA         J2_PIO_DATA
#define TESTROM_PIO_DATA_ASM     "0x40000008"
#define TESTROM_PIO_DIR_ASM      "0x40000004"
#else
#include <stdint.h>
#define TESTROM_PIO_BYTES(value) ".byte 0,0,0," value
struct __attribute__((scalar_storage_order("big-endian"), may_alias)) reference_pio {
    uint32_t value;
};
#define TESTROM_PIO_DATA         (((volatile struct reference_pio *)0xff000004)->value)
#define TESTROM_PIO_DATA_ASM     "0xFF000004"
#define TESTROM_PIO_DIR_ASM      "0xFF000008"
#endif

#endif
