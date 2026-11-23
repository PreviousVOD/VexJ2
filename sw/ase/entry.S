/* Diagnostic ASE monitor: version and GO, preserving the full application context. */
.section .vectors,"a"
.long ase_entry
.long 0xe0011000
.org 0x20
.long ase_unsupported
.long ase_unsupported
.org 0x40
.long 0 /* Hardware R0 save slot. */
.section .text,"ax"
.global ase_entry
ase_entry:
 mov.l r0,@-r15
 mov.l r1,@-r15
 mov.l r2,@-r15
 mov.l r3,@-r15
 mov.l r4,@-r15
 mov.l r5,@-r15
 mov.l r6,@-r15
 mov.l r7,@-r15
 mov.l r8,@-r15
 mov.l r9,@-r15
 mov.l r10,@-r15
 mov.l r11,@-r15
 mov.l r12,@-r15
 mov.l r13,@-r15
 mov.l r14,@-r15
 stc.l gbr,@-r15
 stc.l vbr,@-r15
 sts.l mach,@-r15
 sts.l macl,@-r15
 sts.l pr,@-r15
 mov.l udi_base,r8
 mov.l break_word,r0
command_exchange:
 bsr exchange
 nop
 swap.w r0,r0
 extu.b r0,r0
 cmp/eq #9,r0
 bt resume
 tst r0,r0
 bf unsupported
 mov.l version_word,r0
 bra command_exchange
 nop
unsupported:
 mov.l error_word,r0
 bra command_exchange
 nop
resume:
 lds.l @r15+,pr
 lds.l @r15+,macl
 lds.l @r15+,mach
 ldc.l @r15+,vbr
 ldc.l @r15+,gbr
 mov.l @r15+,r14
 mov.l @r15+,r13
 mov.l @r15+,r12
 mov.l @r15+,r11
 mov.l @r15+,r10
 mov.l @r15+,r9
 mov.l @r15+,r8
 mov.l @r15+,r7
 mov.l @r15+,r6
 mov.l @r15+,r5
 mov.l @r15+,r4
 mov.l @r15+,r3
 mov.l @r15+,r2
 mov.l @r15+,r1
 mov.l @r15+,r0
 .word 0x004b /* ASE-only return, non-delayed. */
 nop
exchange:
 mov.l r0,@(8,r8)
 mov #1,r0
 mov.l r0,@(4,r8)
1:
 mov.l @(4,r8),r0
 tst r0,r0
 bf 1b
 mov.l @(8,r8),r0
 rts
 nop
ase_unsupported:
 bra ase_unsupported
 nop
.align 2
udi_base: .long 0xe0000100
break_word: .long 0x42524b0c
version_word: .long 0x54471020
error_word: .long 0xbad00000
