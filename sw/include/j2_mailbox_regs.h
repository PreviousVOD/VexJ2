/* Generated from MailboxRegisters. Do not edit. */
#ifndef J2_MAILBOX_REGS_H
#define J2_MAILBOX_REGS_H

#include <stdint.h>

#define J2_MAILBOX_STRIDE          UINT32_C(0x10)
#define J2_MAILBOX_CR_OFFSET       UINT32_C(0x0)
#define J2_MAILBOX_SR_OFFSET       UINT32_C(0x4)
#define J2_MAILBOX_WDATA_OFFSET    UINT32_C(0x8)
#define J2_MAILBOX_RDATA_OFFSET    UINT32_C(0xc)
#define J2_MAILBOX_IE              UINT32_C(0x1)
#define J2_MAILBOX_IF              UINT32_C(0x1)
#define J2_MAILBOX_OVERRUN         UINT32_C(0x2)
#define J2_MAILBOX_WATERMARK_SHIFT UINT32_C(0x4)
#define J2_MAILBOX_WATERMARK_MASK  UINT32_C(0xf0)
#define J2_MAILBOX_COUNT_SHIFT     UINT32_C(0x4)
#define J2_MAILBOX_COUNT_MASK      UINT32_C(0xf0)
#define J2_MAILBOX_DEPTH_SHIFT     UINT32_C(0x1b)
#define J2_MAILBOX_DEPTH_MASK      UINT32_C(0xf8000000)

#endif
