/* Callable probes for the SH-2 software-manual instruction forms. */
.section .text
.align 2
.global _isa_execute
_isa_execute:
    stc.l sr,@-r15
    sts.l pr,@-r15
    mov #-1,r2
    lds r2,mach
    lds r2,macl
    mov.l @r7,r2
    ldc r2,sr
    mov r5,r0
    jsr @r4
    mov r6,r1
    mov.l r0,@(4,r7)
    stc sr,r2
    mov.l r2,@(8,r7)
    sts mach,r2
    mov.l r2,@(12,r7)
    sts macl,r2
    mov.l r2,@(16,r7)
    mov.l r1,@(20,r7)
    lds.l @r15+,pr
    ldc.l @r15+,sr
    rts
    nop

.global _isa_memory_op
_isa_memory_op:
    stc.l gbr,@-r15
    sts.l pr,@-r15
    mov.l @(12,r5),r3
    ldc r3,gbr
    mov.l @r5,r0
    mov.l @(4,r5),r1
    mov.l @(8,r5),r2
    jsr @r4
    sett
    stc sr,r3
    mov.l r0,@r5
    mov.l r1,@(4,r5)
    mov.l r2,@(8,r5)
    mov.l r3,@(16,r5)
    lds.l @r15+,pr
    ldc.l @r15+,gbr
    rts
    nop

/* Verify both directions and both addressing forms separately, including
 * write masking on SR and the memory effective address and post-update. */
.macro special reg, get, put, form, is_sr=0
    \get \reg,r6
    mov.l 5f,r7
    mov.l 3f,r0
    \put r0,\reg
    \get \reg,r1
    mov.l 4f,r3
    cmp/eq r3,r1
    bf 8f
    mov r4,r2
    add #8,r2
    /* Reinstall SR because CMP/EQ itself writes T. */
    \put r0,\reg
    \get\().l \reg,@-r2
    mov.l @(4,r4),r1
    cmp/eq r3,r1
    bf 8f
    mov r4,r1
    add #4,r1
    cmp/eq r1,r2
    bf 8f
    mov.l 6f,r0
    mov.l r0,@r4
    mov r4,r2
    \put\().l @r2+,\reg
    \get \reg,r3
    cmp/eq r0,r3
    bf 8f
    cmp/eq r1,r2
    bf 8f
    bra 9f
    \put r6,\reg
8:
    \put r6,\reg
    mov r7,r0
    rts
    nop
.align 2
.if \is_sr
3: .long 0xffffffff
4: .long 0x000003f3
6: .long 0x000000f0
.else
3: .long 0x1234ffaa
4: .long 0x1234ffaa
6: .long 0x89abcdef
.endif
5: .long \form
9:
.endm

.global _isa_control
_isa_control:
    special sr,stc,ldc,0x400e,1
    special gbr,stc,ldc,0x401e
    special vbr,stc,ldc,0x402e
    special mach,sts,lds,0x400a
    special macl,sts,lds,0x401a
    special pr,sts,lds,0x402a
    mov #0,r0
    rts
    nop

/* Each conditional branch runs taken and untaken with distinct path markers.
 * Changes to T in a delay slot cannot change the branch already selected. */
.macro conditional op, set, delayed
    mov #0,r0
    \set
    \op 1f
.if \delayed
    add #1,r0
.else
    add #32,r0
.endif
    add #16,r0
1:
.endm
.global _isa_branches
_isa_branches:
    sts.l pr,@-r15
    conditional bt,sett,0
    cmp/eq #0,r0
    bf 8f
    conditional bt,clrt,0
    cmp/eq #48,r0
    bf 8f
    conditional bf,clrt,0
    cmp/eq #0,r0
    bf 8f
    conditional bf,sett,0
    cmp/eq #48,r0
    bf 8f
    conditional bt/s,sett,1
    cmp/eq #1,r0
    bf 8f
    conditional bt/s,clrt,1
    cmp/eq #17,r0
    bf 8f
    conditional bf/s,clrt,1
    cmp/eq #1,r0
    bf 8f
    conditional bf/s,sett,1
    cmp/eq #17,r0
    bf 8f
    sett
    bt/s 1f
    clrt
    bra 8f
    nop
1:  bt 8f
    mov #0,r0
    mov.l braf_delta,r1
braf_site:
    braf r1
    add #1,r0
    bra 8f
    nop
braf_target:
    mov.l bsrf_delta,r1
bsrf_site:
    bsrf r1
    add #2,r0
bsrf_return:
    cmp/eq #7,r0
    bf 8f
    mov.l bsrf_link,r1
    cmp/eq r1,r2
    bf 8f
    bsr call_target
    add #8,r0
bsr_return:
    mov.l bsr_link,r1
    cmp/eq r1,r2
    bf 8f
    mov.l jsr_pointer,r1
    jsr @r1
    add #16,r0
jsr_return:
    mov.l jsr_link,r1
    cmp/eq r1,r2
    bf 8f
    mov.l jmp_pointer,r1
    jmp @r1
    add #32,r0
    bra 8f
    nop
jmp_target:
    cmp/eq #67,r0
    bf 8f
    mova literal,r0
    mov.l literal_address,r1
    cmp/eq r1,r0
    bf 8f
    mov.w signed_word,r0
    mov #-127,r1
    cmp/eq r1,r0
    bf 8f
    mov.l literal,r0
    mov.l literal_copy,r1
    cmp/eq r1,r0
    bf 8f
    mov #0,r0
    bra 9f
    nop
8:  mov #1,r0
9:  lds.l @r15+,pr
    rts
    nop
bsrf_target:
    sts pr,r2
    rts
    add #4,r0
call_target:
    sts pr,r2
    rts
    add #2,r0
.align 2
braf_delta: .long braf_target - (braf_site + 4)
bsrf_delta: .long bsrf_target - (bsrf_site + 4)
bsrf_link: .long bsrf_return
bsr_link: .long bsr_return
jsr_link: .long jsr_return
jsr_pointer: .long call_target
jmp_pointer: .long jmp_target
literal: .long 0x89abcdef
literal_address: .long literal
literal_copy: .long 0x89abcdef
signed_word: .word 0xff81

/* This trap returns through the untouched hardware frame. The handler
 * replaces live SR before RTE. Its slot observes the restored T bit. */
.align 2
.global _isa_trapa
_isa_trapa:
    stc sr,r3
    mov.l trap_cont,r1
    mov.l r1,@r4
    mov.l r15,@(24,r4)
    mov.l trap_sr,r2
    ldc r2,sr
    trapa #32
trap_return:
    stc sr,r0
    mov.l r0,@(20,r4)
    mov.l r15,@(28,r4)
    mov.l r2,@(32,r4)
    ldc r3,sr
    rts
    nop
.align 2
trap_cont: .long trap_return
trap_sr: .long 0x3f3

.global _isa_trap32
_isa_trap32:
    mov.l trap_context,r1
    mov.l @r15,r0
    mov.l r0,@(4,r1)
    mov.l @(4,r15),r0
    mov.l r0,@(8,r1)
    mov #32,r0
    mov.l r0,@(12,r1)
    mov.l @(16,r1),r0
    add #1,r0
    mov.l r0,@(16,r1)
    mov.l r15,@(36,r1)
    mov #-16,r0
    extu.b r0,r0
    ldc r0,sr
    rte
    movt r2
.align 2
trap_context: .long _isa_context

/* A delay-slot PC-relative operand sees the resolved branch target + 2.
 * MOVA rounds that PC down to a word boundary before adding displacement. */
.global _isa_slot_word
_isa_slot_word:
    bra 1f
    .word 0x9001
    .word 0x1234,0x5678
1:  rts
    nop
    .word 0xff81
.global _isa_slot_mova
_isa_slot_mova:
    bra 1f
    .word 0xc701
.align 2
    nop
1:  rts
    nop
    nop
.global _isa_slot_literal
_isa_slot_literal:
    .long 0x12345678
