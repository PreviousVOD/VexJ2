#ifndef J2_INTC_H
#define J2_INTC_H

#include <stdint.h>

/* App */
#include "board.h"
#include "j2_intc_regs.h"

static inline void intc_enable(unsigned irq) {
    J2_INTC_ISER(irq / 32U) = J2_INTC_IRQ_MASK(irq);
}

static inline void intc_disable(unsigned irq) {
    J2_INTC_ICER(irq / 32U) = J2_INTC_IRQ_MASK(irq);
}

static inline void intc_set_priority(unsigned irq, unsigned priority) {
    uint32_t shift        = J2_INTC_IPR_SHIFT(irq);
    uint32_t value        = J2_INTC_IPR(irq / 8U);
    J2_INTC_IPR(irq / 8U) = (value & ~(UINT32_C(15) << shift)) | ((priority & 15U) << shift);
}

/* Call with SR.I=15 before enabling peripheral sources. NMI remains independent. */
static inline void intc_reset(void) {
    for (unsigned word = 0; word < J2_INTC_CONTROL_WORDS; ++word) {
        J2_INTC_ICER(word) = UINT32_MAX;
        J2_INTC_ICPR(word) = UINT32_MAX;
    }
    for (unsigned word = 0; word < J2_INTC_PRIORITY_WORDS; ++word) {
        J2_INTC_IPR(word) = 0;
    }
}

#endif
