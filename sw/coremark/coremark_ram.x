OUTPUT_FORMAT("elf32-sh")
OUTPUT_ARCH(sh)
ENTRY(_coremark_start)
MEMORY
{
  ram : ORIGIN = J2_RAM_BASE, LENGTH = J2_RAM_BYTES
}
SECTIONS
{
  .text : { KEEP(*(.text.start)) *(.text*) *(.rodata*) . = ALIGN(4); } > ram
  .data : {
    _data_start = .; *(.data*) . = ALIGN(4); _data_end = .;
  } > ram
  _data_load = LOADADDR(.data);
  .bss (NOLOAD) : {
    _bss_start = .; *(.bss*) *(COMMON) . = ALIGN(4); _bss_end = .;
  } > ram
  _stack_top = ORIGIN(ram) + LENGTH(ram);
  ASSERT(_bss_end <= ORIGIN(ram) + LENGTH(ram) - 0x2000, "CoreMark overlaps stack")
}
