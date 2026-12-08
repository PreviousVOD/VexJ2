OUTPUT_ARCH(sh)
ENTRY(_relocate_start)
MEMORY
{
  flash : ORIGIN = 0x10000020, LENGTH = J2_XIP_BYTES - 32
  run : ORIGIN = J2_RUN_BASE, LENGTH = J2_RUN_BYTES
  sram : ORIGIN = 0x8000, LENGTH = J2_SRAM_BYTES
}
SECTIONS
{
  .boot ORIGIN(flash) : {
    KEEP(*(.text.relocate))
    *(.rodata.xip_probe)
    . = ALIGN(4);
  } > flash
  .text ORIGIN(run) : {
    RUN_TEXT = .;
    *(.text.start) *(.text*) *(.rodata*)
    . = ALIGN(4); END_TEXT = .;
  } > run AT > flash
  LOAD_TEXT = LOADADDR(.text);
  .data (ORIGIN(run) == ORIGIN(sram) ? END_TEXT : ORIGIN(sram)) : {
    _data_start = .; *(.data*) . = ALIGN(4); _data_end = .;
  } > sram AT > flash
  _data_load = LOADADDR(.data);
  .bss (NOLOAD) : {
    _bss_start = .; *(.bss*) *(COMMON) . = ALIGN(4); _bss_end = .;
  } > sram
  ASSERT(_relocate_start == ORIGIN(flash), "Missing flash entry stub")
  ASSERT(_bss_end <= ORIGIN(sram) + LENGTH(sram) - 1024, "ISA payload overlaps stack")
}
