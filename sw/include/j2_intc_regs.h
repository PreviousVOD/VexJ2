/* Generated from IntcConfig and IntcRegisters. Do not edit. */
#ifndef J2_GENERATED_INTC_H
#define J2_GENERATED_INTC_H

#include <stdint.h>

#include "j2_mmio.h"

#define J2_INTC_VECTOR_BASE    UINT32_C(0x40)
#define J2_INTC_NMI_VECTOR     UINT32_C(0xb)
#define J2_INTC_NMI_OFFSET     UINT32_C(0x0)
#define J2_INTC_ISER_OFFSET    UINT32_C(0x10)
#define J2_INTC_ICER_OFFSET    UINT32_C(0x30)
#define J2_INTC_ISPR_OFFSET    UINT32_C(0x50)
#define J2_INTC_ICPR_OFFSET    UINT32_C(0x70)
#define J2_INTC_IPR_OFFSET     UINT32_C(0x100)
#define J2_INTC_CONTROL_WORDS  UINT32_C(0x8)
#define J2_INTC_PRIORITY_WORDS UINT32_C(0x20)

#define J2_INTC_BASE        UINT32_C(0xe0000900)
#define J2_INTC_REG(offset) J2_LE32(J2_INTC_BASE + (offset))
#define J2_INTC_ISER(word)  J2_INTC_REG(J2_INTC_ISER_OFFSET + 4U * (word))
#define J2_INTC_ICER(word)  J2_INTC_REG(J2_INTC_ICER_OFFSET + 4U * (word))
#define J2_INTC_ISPR(word)  J2_INTC_REG(J2_INTC_ISPR_OFFSET + 4U * (word))
#define J2_INTC_ICPR(word)  J2_INTC_REG(J2_INTC_ICPR_OFFSET + 4U * (word))
#define J2_INTC_IPR(word)   J2_INTC_REG(J2_INTC_IPR_OFFSET + 4U * (word))

#define J2_INTC_WORD_OFFSET(irq)     (((uint32_t)(irq) / 32U) * 4U)
#define J2_INTC_IRQ_MASK(irq)        (UINT32_C(1) << ((uint32_t)(irq) % 32U))
#define J2_INTC_IPR_WORD_OFFSET(irq) (J2_INTC_IPR_OFFSET + ((uint32_t)(irq) / 8U) * 4U)
#define J2_INTC_IPR_SHIFT(irq)       (((uint32_t)(irq) % 8U) * 4U)

#endif
