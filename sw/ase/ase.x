OUTPUT_ARCH(sh)
ENTRY(ase_entry)
MEMORY { ASE (rwx) : ORIGIN = 0xe0010000, LENGTH = 4096 }
SECTIONS {
 .vectors : { KEEP(*(.vectors)) } > ASE
 .text : { *(.text*) *(.rodata*) . = ALIGN(4); } > ASE
 .data : { *(.data*) . = ALIGN(4); } > ASE
 .bss : { *(.bss*) *(COMMON) } > ASE
 ase_workspace_end = ALIGN(4);
 ASSERT(ase_workspace_end <= 0xe0010bf0, "ASE workspace overlaps probe scratch or stack")
 /DISCARD/ : { *(.comment) *(.note*) }
}
