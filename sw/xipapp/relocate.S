/* The ROM enters this stub in flash. Copy linked code before installing its VBR. */
.section .text.relocate
.align 2
.global _relocate_start
_relocate_start:
  mov.l source, r0
  mov.l destination, r1
  mov.l limit, r2
1:
  cmp/hs r2, r1
  bt 2f
  mov.l @r0+, r3
  mov.l r3, @r1
  bra 1b
  add #4, r1
2:
  mov.l entry, r0
  jmp @r0
  nop
.align 2
source: .long LOAD_TEXT
destination: .long RUN_TEXT
limit: .long END_TEXT
entry: .long _xip_start
