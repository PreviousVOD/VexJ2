#ifndef J2_CORE_CONTROL_REGS_H
#define J2_CORE_CONTROL_REGS_H

#include <stdint.h>

#define J2_CORE_CONTROL_CR_OFFSET    UINT32_C(0)
#define J2_CORE_CONTROL_VECTOR(core) (UINT32_C(4) + (uint32_t)(core) * UINT32_C(4))

#endif
