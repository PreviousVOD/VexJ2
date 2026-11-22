.section .vect, "ax", @progbits
.align 2
.long _coremark_start
#ifdef J2_COREMARK_DDR
.long _stack_top
#else
.long (0x00008000 + J2_SRAM_BYTES)
#endif
