/* SH-2 ASE context frame in host register-index order, lowest index at SP. */
.section .vectors,"aw"
.long ase_entry
.long 0xe0011000
.org 0x20
.long ase_unused
.long ase_ubc_entry
.org 0x40
.long 0 /* R0 saved by the debug-entry sequencer */
.global ase_last_error
ase_last_error: .long 0

.section .text,"ax"
.global ase_entry
ase_entry:
 bra ase_save
 mov #12,r0
ase_ubc_entry:
 mov #4,r0
ase_save:
 /* Hardware saved application R0. Carry the break reason until R5 is free. */
 add #-4,r15 /* frame[22], filled below with the saved application SP */
 mov.l r14,@-r15
 mov.l r13,@-r15
 mov.l r12,@-r15
 mov.l r11,@-r15
 mov.l r10,@-r15
 mov.l r9,@-r15
 mov.l r8,@-r15
 sts.l macl,@-r15
 sts.l mach,@-r15
 sts.l pr,@-r15
 .word 0x0e9b /* saved PC -> R14 */
 mov.l r14,@-r15
 stc.l vbr,@-r15
 stc.l gbr,@-r15
 stc.l sr,@-r15
 mov.l r7,@-r15
 mov.l r6,@-r15
 mov.l r5,@-r15
 mov r0,r5
 mov.l r4,@-r15
 mov.l r3,@-r15
 mov.l r2,@-r15
 mov.l r1,@-r15
 mov.l r0_slot,r0
 mov.l @r0,r0
 mov.l r0,@-r15
 mov r15,r1
 add #88,r1
 mov.l udi_base,r0
 mov.l @(24,r0),r0
#if __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__
 swap.b r0,r0
 swap.w r0,r0
 swap.b r0,r0
#endif
 mov.l r0,@r1
 mov.l private_vbr,r0
 ldc r0,vbr
 mov.l command_loop,r0
 jsr @r0
 mov r15,r4

 /* The private PPB register supplies the J2 application stack on return.
  * Index 22 (88 bytes) is beyond MOV.L's four-bit scaled displacement. */
 mov.l udi_base,r1
 mov r15,r2
 add #88,r2
 mov.l @r2,r0
#if __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__
 swap.b r0,r0
 swap.w r0,r0
 swap.b r0,r0
#endif
 mov.l r0,@(24,r1)
 mov.l @r15+,r0
 mov.l @r15+,r1
 mov.l @r15+,r2
 mov.l @r15+,r3
 mov.l @r15+,r4
 mov.l @r15+,r5
 mov.l @r15+,r6
 mov.l @r15+,r7
 ldc.l @r15+,sr
 ldc.l @r15+,gbr
 ldc.l @r15+,vbr
 mov.l @r15+,r14
 .word 0x0e8b /* R14 -> saved PC */
 lds.l @r15+,pr
 lds.l @r15+,mach
 lds.l @r15+,macl
 mov.l @r15+,r8
 mov.l @r15+,r9
 mov.l @r15+,r10
 mov.l @r15+,r11
 mov.l @r15+,r12
 mov.l @r15+,r13
 mov.l @r15+,r14
 add #4,r15
 .word 0x004b
 nop
ase_unused:
 bra ase_unused
 nop
.align 2
udi_base: .long 0xe0000100
r0_slot: .long 0xe0010040
private_vbr: .long fault_vectors
command_loop: .long ase_monitor

/* The guarded function takes R4/R5. An injected sequence may use R0-R14,
 * MACH and MACL as scratch. Save the SH C ABI's nonvolatile registers. */
.global ase_call
ase_call:
 sts.l pr,@-r15
 mov.l r8,@-r15
 mov.l r9,@-r15
 mov.l r10,@-r15
 mov.l r11,@-r15
 mov.l r12,@-r15
 mov.l r13,@-r15
 mov.l r14,@-r15
 mov.l access_fault_slot,r0
 mov #0,r1
 mov.l r1,@r0
 mov.l recovery_slot,r0
 mov.l r15,@r0
 mov r4,r0
 mov r5,r4
 jsr @r0
 mov r6,r5
guard_return:
 mov.l @r15+,r14
 mov.l @r15+,r13
 mov.l @r15+,r12
 mov.l @r15+,r11
 mov.l @r15+,r10
 mov.l @r15+,r9
 mov.l @r15+,r8
 lds.l @r15+,pr
 rts
 nop

/* Vector 9 includes alignment and bus errors. RTE drops the private
 * exception frame and restores monitor SR before unwinding the guarded call. */
guard_fault:
 mov.l recovery_target,r0
 mov.l r0,@r15
 rte
 nop
guard_recover:
 mov.l recovery_slot,r0
 mov.l @r0,r15
 mov.l error_slot,r1
 mov.l error_value,r0
 mov.l r0,@r1
 mov.l access_fault_slot,r1
 mov.l r0,@r1
 bra guard_return
 nop
.align 2
access_fault_slot: .long ase_access_fault
recovery_slot: .long recovery_sp
recovery_target: .long guard_recover
error_slot: .long ase_last_error
error_value: .long 0xbad00000
fault_vectors:
 .rept 13
 .long guard_fault
 .endr
.section .bss
.align 2
recovery_sp: .space 4
.global ase_access_fault
ase_access_fault: .space 4
