#ifndef J2_CMT_REGS_H
#define J2_CMT_REGS_H

#ifndef __ASSEMBLER__
#include <stdint.h>

#include "j2_mmio.h"
#endif

/* SH7124/SH7125 CMT offsets, relative to the board-selected base. */
#ifndef J2_CMT_BASE
#define J2_CMT_BASE 0x40003000
#endif
#define J2_CMT_CMSTR_OFFSET          0x00
#define J2_CMT_CMCSR_OFFSET(channel) (0x02 + 6 * (channel))
#define J2_CMT_CMCNT_OFFSET(channel) (0x04 + 6 * (channel))
#define J2_CMT_CMCOR_OFFSET(channel) (0x06 + 6 * (channel))

#define J2_CMT_CMSTR_ADDRESS          (J2_CMT_BASE + J2_CMT_CMSTR_OFFSET)
#define J2_CMT_CMCSR_ADDRESS(channel) (J2_CMT_BASE + J2_CMT_CMCSR_OFFSET(channel))
#define J2_CMT_CMCNT_ADDRESS(channel) (J2_CMT_BASE + J2_CMT_CMCNT_OFFSET(channel))
#define J2_CMT_CMCOR_ADDRESS(channel) (J2_CMT_BASE + J2_CMT_CMCOR_OFFSET(channel))

#ifndef __ASSEMBLER__
#define J2_CMT_CMSTR          J2_REG16(J2_CMT_BASE, J2_CMT_CMSTR_OFFSET)
#define J2_CMT_CMCSR(channel) J2_REG16(J2_CMT_BASE, J2_CMT_CMCSR_OFFSET(channel))
#define J2_CMT_CMCNT(channel) J2_REG16(J2_CMT_BASE, J2_CMT_CMCNT_OFFSET(channel))
#define J2_CMT_CMCOR(channel) J2_REG16(J2_CMT_BASE, J2_CMT_CMCOR_OFFSET(channel))
#define J2_CMT_CMF            0x0080u
#define J2_CMT_CMIE           0x0040u
#define J2_CMT_CKS_DIV8       0u
#define J2_CMT_CKS_DIV32      1u
#define J2_CMT_CKS_DIV128     2u
#define J2_CMT_CKS_DIV512     3u
#define J2_CMT_STR(channel)   (1u << (channel))
#endif

#endif
