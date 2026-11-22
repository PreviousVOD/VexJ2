OUTPUT_FORMAT("elf32-sh")
OUTPUT_ARCH(sh)
ENTRY(_coremark_start)
MEMORY
{
  xip : ORIGIN = DEFINED(J2_ROM_SIM) ? 0 : 0x10000020, LENGTH = 0x00007fe0
  ddr : ORIGIN = J2_MEMORY_BASE, LENGTH = 0x00040000
}
SECTIONS
{
  .vect : { KEEP(*(.vect)) } > xip
  .boot : { KEEP(*(.text.start)) . = ALIGN(4); } > xip
  .text : {
    _text_start = .; *(.text*) *(.rodata*) . = ALIGN(4); _text_end = .;
  } > ddr AT > xip
  _text_load = LOADADDR(.text);
  .data : {
    _data_start = .; *(.data*) . = ALIGN(4); _data_end = .;
  } > ddr AT > xip
  _data_load = LOADADDR(.data);
  .bss (NOLOAD) : {
    _bss_start = .; *(.bss*) *(COMMON) . = ALIGN(8); _bss_end = .;
  } > ddr
  _stack_top = ORIGIN(ddr) + LENGTH(ddr);
  ASSERT(_bss_end <= _stack_top - 0x2000, "CoreMark DDR data overlaps CPU0 stack")
}
