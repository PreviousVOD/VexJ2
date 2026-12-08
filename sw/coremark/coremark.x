OUTPUT_ARCH(sh)
ENTRY(_coremark_start)
STACK_BYTES = DEFINED(J2_STACK_BYTES) ? J2_STACK_BYTES : 0x2000;
MEMORY
{
  xip : ORIGIN = DEFINED(J2_DEBUG_XIP_BASE) ? J2_DEBUG_XIP_BASE : 0x10000020,
        LENGTH = 0x10100000 - ORIGIN(xip)
  sram : ORIGIN = 0x00008000, LENGTH = J2_SRAM_BYTES - STACK_BYTES
}
SECTIONS
{
  .text : { KEEP(*(.text.start)) *(.text*) *(.rodata*) . = ALIGN(4); } > xip
  .data : {
    _data_start = .; *(.data*) . = ALIGN(4); _data_end = .;
  } > sram AT > xip
  _data_load = LOADADDR(.data);
  .bss (NOLOAD) : {
    _bss_start = .; *(.bss*) *(COMMON) . = ALIGN(4); _bss_end = .;
  } > sram
  /* Reserve the top of SRAM for the stack. */
  ASSERT(_bss_end <= (0x00008000 + J2_SRAM_BYTES - STACK_BYTES), "CoreMark data overlaps stack")
}
