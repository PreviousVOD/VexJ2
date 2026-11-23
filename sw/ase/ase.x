OUTPUT_ARCH(sh)
ENTRY(ase_entry)
MEMORY { ASE (rwx) : ORIGIN = 0xe0010000, LENGTH = 4096 }
SECTIONS {
 .vectors : { KEEP(*(.vectors)) } > ASE
 .text : { *(.text*) *(.rodata*) } > ASE
 .data : { *(.data*) } > ASE
 .bss : { *(.bss*) *(COMMON) } > ASE
 . = ALIGN(4);
 ASSERT(. <= 0xe0010c00, "ASE code exceeds 3 KiB")
 /DISCARD/ : { *(.comment) *(.note*) }
}
