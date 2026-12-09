#ifndef J2_XIP_ISA_H
#define J2_XIP_ISA_H

#include <stdint.h>

int isa_integer(void);
int isa_addressing(void);
int isa_case_failure(const char *name, uint16_t opcode, uint32_t actual, uint32_t expected);

#endif
