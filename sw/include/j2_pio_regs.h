#ifndef J2_PIO_REGS_H
#define J2_PIO_REGS_H

#include <stdint.h>

#include "j2_mmio.h"

#define J2_PIO_BASE                 UINT32_C(0x40000000)
#define J2_PIO_REG(offset)          J2_LE32(J2_PIO_BASE + (offset))
#define J2_PIO_CR                   J2_PIO_REG(0x00)
#define J2_PIO_DIR                  J2_PIO_REG(0x04)
#define J2_PIO_DATA                 J2_PIO_REG(0x08)
#define J2_PIO_ISR                  J2_PIO_REG(0x0c)
#define J2_PIO_ICR(word)            J2_PIO_REG(0x10 + 4U * (word))
#define J2_PIO_CR_IE                UINT32_C(1)
#define J2_PIO_IRQ_DISABLED         UINT32_C(0)
#define J2_PIO_IRQ_RISING           UINT32_C(1)
#define J2_PIO_IRQ_FALLING          UINT32_C(2)
#define J2_PIO_IRQ_RESERVED         UINT32_C(3)
#define J2_PIO_ICR_SHIFT(pin)       (2U * ((pin) % 16U))
#define J2_PIO_ICR_FIELD(pin, mode) ((uint32_t)(mode) << J2_PIO_ICR_SHIFT(pin))

#endif
