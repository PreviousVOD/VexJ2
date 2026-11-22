/* Generated from J2Ppb and J2UbcRegisters. Do not edit. */
#ifndef J2_UBC_REGS_H
#define J2_UBC_REGS_H

#include <stdint.h>

#define J2_ASE_RAM_BASE            UINT32_C(0xe0010000)
#define J2_ASE_RAM_BYTES           UINT32_C(0x1000)
#define J2_ASE_UBC_BASE            UINT32_C(0xe0000200)
#define J2_USER_UBC_BASE           UINT32_C(0xe0000300)
#define J2_ASE_UBC_CHANNELS        UINT32_C(0xa)
#define J2_USER_UBC_CHANNELS       UINT32_C(0x2)
#define J2_UBC_BRCR                UINT32_C(0xc0)
#define J2_UBC_ASE_ENABLE          UINT32_C(0xcc)
#define J2_UBC_ASE_STATUS          UINT32_C(0xf0)
#define J2_UBC_BBR0                UINT32_C(0xa0)
#define J2_UBC_BBR1                UINT32_C(0xb0)
#define J2_USER_UBC_BBR_WORD_SHIFT UINT32_C(0x10)
#define J2_UBC_BBR_INSTRUCTION     UINT32_C(0x54)
#define J2_UBC_BBR_DATA_READ       UINT32_C(0x64)
#define J2_UBC_BBR_DATA_WRITE      UINT32_C(0x68)
#define J2_UBC_BBR_DBE             UINT32_C(0x1000)
#define J2_UBC_BBR_UBID            UINT32_C(0x2000)
#define J2_UBC_PCB0                UINT32_C(0x20)
#define J2_UBC_PCB1                UINT32_C(0x40)
#define J2_UBC_PCB2                UINT32_C(0x80)
#define J2_ASE_UBC_CMF0            UINT32_C(0x20)
#define J2_ASE_UBC_CMF1            UINT32_C(0x10)
#define J2_ASE_UBC_CMF2            UINT32_C(0x8000)
#define J2_ASE_UBC_CMF3            UINT32_C(0x4000)
#define J2_ASE_UBC_CMF4            UINT32_C(0x2000)
#define J2_ASE_UBC_CMF5            UINT32_C(0x1000)
#define J2_ASE_UBC_CMF6            UINT32_C(0x800)
#define J2_ASE_UBC_CMF7            UINT32_C(0x400)
#define J2_ASE_UBC_CMF8            UINT32_C(0x200)
#define J2_ASE_UBC_CMF9            UINT32_C(0x100)
#define J2_USER_UBC_CMF0           UINT32_C(0x8000)
#define J2_USER_UBC_CMF1           UINT32_C(0x4000)

#define J2_UBC_BAR(n)  ((uint32_t)(n) * UINT32_C(0x10))
#define J2_UBC_BAMR(n) (J2_UBC_BAR(n) + UINT32_C(4))
#define J2_UBC_BDR(n)  (J2_UBC_BAR(n) + UINT32_C(8))
#define J2_UBC_BDMR(n) (J2_UBC_BAR(n) + UINT32_C(12))

#endif
