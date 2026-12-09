#include <stdint.h>

/* App */
#include "isa.h"
#include "j2_scif.h"

extern const uint32_t isa_atomic_begin[], isa_atomic_end[];
extern uint32_t       isa_pc_relative(void);
extern int      isa_bad_mach(volatile uint32_t *), isa_bad_macl(volatile uint32_t *), isa_bad_sr(volatile uint32_t *);
extern int      isa_forward(volatile uint32_t *), isa_mul_pipeline(volatile uint32_t *);
extern int      isa_fetch_call(uint32_t, volatile uint32_t *);
extern void     isa_macl(volatile uint32_t *), isa_macw(volatile uint32_t *);
extern int      isa_bad_long(volatile uint32_t *), isa_bad_word(volatile uint32_t *);
extern int      isa_bad_store_long(volatile uint32_t *), isa_bad_store_word(volatile uint32_t *);
extern int      isa_bad_postinc(volatile uint32_t *), isa_bus_error(volatile uint32_t *);
extern int      isa_delay_fault(volatile uint32_t *), isa_fetch_error(volatile uint32_t *);
extern int      isa_branches(void);
extern void     isa_trapa(volatile uint32_t *);
extern uint32_t isa_slot_word(void), isa_slot_mova(void);
extern const uint32_t isa_slot_literal;

volatile uint32_t isa_context[16];
static uint32_t   sram_code[16];
static uint32_t   sram_atomic_word;

static int failure(const char *name, uint32_t actual, uint32_t expected) {
    uart_puts("ISA FAIL ");
    uart_puts(name);
    uart_tx(' ');
    uart_hex(actual, 8);
    uart_puts(" expected ");
    uart_hex(expected, 8);
    uart_tx('\n');

    return 0;
}

int isa_case_failure(const char *name, uint16_t opcode, uint32_t actual, uint32_t expected) {
    uart_puts("Opcode ");
    uart_hex(opcode, 4);
    uart_tx(' ');

    return failure(name, actual, expected);
}

static int atomics(uint32_t code, uint32_t data) {
    volatile uint32_t *destination = (volatile uint32_t *)code;
    const uint32_t    *source      = isa_atomic_begin;
    while (source < isa_atomic_end) {
        *destination++ = *source++;
    }
    int result = ((int (*)(volatile uint32_t *))code)((volatile uint32_t *)data);

    return result ? failure("atomic", result, 0) : 1;
}

/* Convert two 16-bit values in address order to one native 32-bit store. */
static uint32_t halfword_pair(uint32_t pair) {
#if __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__
    return (pair << 16) | (pair >> 16);
#else
    return pair;
#endif
}

static int instruction_fetch(uint32_t address) {
    volatile uint32_t *code = (volatile uint32_t *)address;
    int (*entry)(void)      = (int (*)(void))address;
    code[0]                 = halfword_pair(0xe0017002); /* mov #1,r0; add #2,r0 */
    code[1]                 = halfword_pair(0x000b7004); /* rts; add #4,r0 */
    int result              = entry();
    if (result != 7) {
        return failure("word fetch", result, 7);
    }

    code[0] = halfword_pair(0xe0097002);
    result  = entry();
    if (result != 15) {
        return failure("fetch after code patch", result, 15);
    }

    code[0] = halfword_pair(0xffffe003);
    result  = ((int (*)(void))(address + 2))();
    if (result != 7) {
        return failure("lower-half entry", result, 7);
    }

    code[0] = halfword_pair(0xa002e001); /* bra address+8; mov #1,r0 */
    code[1] = halfword_pair(0xffffffff); /* wrong path: both halfwords illegal */
    code[2] = halfword_pair(0x000b7004);
    result  = entry();
    if (result != 5) {
        return failure("fetch redirect/delay slot", result, 5);
    }

    return 1;
}

/* The fallthrough fetch crosses the physical SDRAM boundary. A taken branch discards it. */
static int discarded_fetch_fault(void) {
    const uintptr_t    end    = J2_MEMORY_BASE + J2_MEMORY_BYTES;
    volatile uint32_t *entry  = (volatile uint32_t *)(end - 4);
    volatile uint32_t *target = (volatile uint32_t *)(end - 0xfc);
    target[0]                 = halfword_pair(0xe04d000b); /* mov #77,r0; rts */
    target[1]                 = halfword_pair(0x00090009); /* delay slot; nop */
    for (unsigned i = 0; i < 2; ++i) {
        *entry         = halfword_pair(i ? 0x00188981 : 0x00088b81); /* sett; bt / clrt; bf */
        isa_context[4] = 0;
        int result     = isa_fetch_call((uint32_t)entry, isa_context);
        if (result != 77) {
            return failure("discarded fallthrough fetch fault", result, 77);
        }

        if (isa_context[4] != 0) {
            return failure("discarded fallthrough fetch fault", result, 77);
        }
    }

    return 1;
}

static int multiply(void) {
    /* high, low, a, b, S, expected high, expected low */
    static const uint32_t cases[][7] = {{0x00010000, 0, 0, 0, 1, 0, 0},
                                        {0x0007ffff, 0xffffffff, 1, 1, 1, 0, 0},
                                        {0xfff80000, 0, 0xffffffff, 1, 1, 0xffffffff, 0xffffffff},
                                        {0xdeadffff, 0xffffffff, 0, 0, 1, 0xffffffff, 0xffffffff},
                                        {0x12340000, 5, 2, 3, 1, 0, 11},
                                        {0x00007fff, 0xffffffff, 1, 1, 1, 0x7fff, 0xffffffff},
                                        {0x00008000, 0, 0xffffffff, 1, 1, 0xffff8000, 0},
                                        {0, 0, 0x80000000, 0x80000000, 1, 0x7fff, 0xffffffff},
                                        {0, 0, 0x80000000, 0x7fffffff, 1, 0xffff8000, 0},
                                        {0x00010000, 0, 0, 0, 0, 0x10000, 0},
                                        {0xffffffff, 0xffffffff, 1, 1, 0, 0, 0}};
    volatile uint32_t    *p          = isa_context;
    unsigned              i, j;
    for (i = 0; i < sizeof(cases) / sizeof(cases[0]); ++i) {
        for (j = 0; j < 4; ++j) {
            p[j] = cases[i][j];
        }
        p[4] = 0xf0 | (cases[i][4] << 1);
        isa_macl(p);
        if (p[5] != cases[i][5]) {
            return failure("MAC.L MACH", p[5], cases[i][5]);
        }

        if (p[6] != cases[i][6]) {
            return failure("MAC.L MACL", p[6], cases[i][6]);
        }

        if (p[7] != (uint32_t)&p[3]) {
            return failure("MAC.L Rm postincrement", p[7], (uint32_t)&p[3]);
        }

        if (p[8] != (uint32_t)&p[4]) {
            return failure("MAC.L Rn postincrement", p[8], (uint32_t)&p[4]);
        }
    }
    static const uint32_t words[][5] = {{0, 0x80000000, 0x7fff0000, 0x12345678, 0xc0008000},
                                        {0x7fffffff, 0x00010000, 0x00010000, 0x12345678, 0x7fffffff},
                                        {0x80000000, 0xffff0000, 0x00010000, 0x12345678, 0x80000000}};
    for (i = 0; i < 3; ++i) {
        p[0] = 0x12345678;
        p[1] = words[i][0];
        p[2] = halfword_pair(words[i][1]);
        p[3] = halfword_pair(words[i][2]);
        p[4] = 0xf2;
        isa_macw(p);
        if (p[5] != words[i][3]) {
            return failure("MAC.W MACH", p[5], words[i][3]);
        }

        if (p[6] != words[i][4]) {
            return failure("MAC.W", p[6], words[i][4]);
        }

        if (p[7] != (uint32_t)&p[2] + 2) {
            return failure("MAC.W Rm postincrement", p[7], (uint32_t)&p[2] + 2);
        }

        if (p[8] != (uint32_t)&p[3] + 2) {
            return failure("MAC.W Rn postincrement", p[8], (uint32_t)&p[3] + 2);
        }
    }

    return 1;
}

static int faults(void) {
    static const struct {
        int (*run)(volatile uint32_t *);
        uint32_t address;
    } tests[]            = {{isa_bad_long, 0x9001},       {isa_bad_word, 0x9001},        {isa_bad_store_long, 0x9001},
                            {isa_bad_store_word, 0x9001}, {isa_bad_postinc, 0x9001},     {isa_bus_error, 0x20000000},
                            {isa_delay_fault, 0x9001},    {isa_fetch_error, 0x20000000}, {isa_bad_mach, 0x9001},
                            {isa_bad_macl, 0x9001},       {isa_bad_sr, 0x9001},          {isa_fetch_error, 0x9001}};
    volatile uint32_t *p = isa_context;
    unsigned           i, j;
    for (i = 0; i < sizeof(tests) / sizeof(tests[0]); ++i) {
        for (j = 0; j < 8; ++j) {
            p[j] = 0;
        }
        p[5]              = (uint32_t)&p[6];
        p[6]              = tests[i].address;
        int      result   = tests[i].run(p);
        uint32_t expected = tests[i].run == isa_fetch_error ? p[6] : p[0];
        if (p[1] != expected) {
            return failure("exception PC", p[1], expected);
        }

        if (p[3] != 9) {
            return failure("exception vector/count", p[3], 9);
        }

        if (p[4] != 1) {
            return failure("exception count", p[4], 1);
        }

        if ((p[2] & 0xf0) != 0xf0) {
            return failure("saved SR", p[2], 0xf0);
        }

        if (result != 77) {
            return failure("fault writeback", result, 77);
        }
    }

    return 1;
}

extern int isa_removed_bgnd(volatile uint32_t *), isa_removed_cas(volatile uint32_t *),
    isa_removed_shad(volatile uint32_t *), isa_removed_shld(volatile uint32_t *), isa_slot_bgnd(volatile uint32_t *),
    isa_slot_cas(volatile uint32_t *), isa_slot_shad(volatile uint32_t *), isa_slot_shld(volatile uint32_t *);

static int removed_extensions(void) {
    typedef int (*test_fn)(volatile uint32_t *);
    static const test_fn tests[] = {isa_removed_bgnd, isa_removed_cas, isa_removed_shad, isa_removed_shld,
                                    isa_slot_bgnd,    isa_slot_cas,    isa_slot_shad,    isa_slot_shld};
    volatile uint32_t   *p       = isa_context;
    for (unsigned i = 0; i < sizeof(tests) / sizeof(tests[0]); ++i) {
        for (unsigned j = 0; j < 6; ++j) {
            p[j] = 0;
        }
        int      result = tests[i](p);
        uint32_t vector = i < 4 ? 4 : 6;
        if (p[3] != vector) {
            return failure("removed extension vector/count", p[3], vector);
        }

        if (p[4] != 1) {
            return failure("removed extension count", p[4], 1);
        }

        if (p[1] != p[5]) {
            return failure("removed extension saved PC", p[1], p[5]);
        }

        if (result != 77) {
            return failure("removed extension state", result, 77);
        }

        if ((p[2] & 0xf0) != 0xf0) {
            return failure("removed extension saved SR", p[2] & 0xf0, 0xf0);
        }
    }

    return 1;
}

static int branches_and_traps(void) {
    if (isa_branches()) {
        return failure("branch target, link or delay slot", 1, 0);
    }

    uint32_t word = isa_slot_word();
    if (word != 0xffffff81) {
        return failure("MOV.W delay-slot PC", word, 0xffffff81);
    }

    uint32_t address = isa_slot_mova();
    if (address != (uintptr_t)&isa_slot_literal) {
        return failure("MOVA delay-slot PC", address, (uintptr_t)&isa_slot_literal);
    }

    volatile uint32_t *p = isa_context;
    p[4]                 = 0;
    isa_trapa(p);
    if (p[3] != 32) {
        return failure("TRAPA vector", p[3], 32);
    }

    if (p[4] != 1) {
        return failure("TRAPA count", p[4], 1);
    }

    if (p[1] != p[0]) {
        return failure("TRAPA return PC", p[1], p[0]);
    }

    if (p[2] != 0x3f3) {
        return failure("TRAPA stacked SR", p[2], 0x3f3);
    }

    if (p[5] != 0x3f3) {
        return failure("RTE restored SR", p[5], 0x3f3);
    }

    if (p[6] != p[7]) {
        return failure("RTE restored R15", p[7], p[6]);
    }

    if (p[8] != 1) {
        return failure("RTE delay-slot T", p[8], 1);
    }

    if (p[9] != p[6] - 8) {
        return failure("TRAPA frame R15", p[9], p[6] - 8);
    }

    /* Section 6 lists thirteen legal instructions forbidden in a delay slot. */
    static const uint16_t forbidden[] = {0x8b00, 0x8900, 0xa000, 0xb000, 0x442b, 0x440b, 0x000b,
                                         0x002b, 0xc320, 0x8f00, 0x8d00, 0x0423, 0x0403};
    for (unsigned i = 0; i < sizeof(forbidden) / sizeof(forbidden[0]); ++i) {
        sram_code[0] = halfword_pair(0xa0020000 | forbidden[i]);
        sram_code[1] = halfword_pair(0x000b0009);
        sram_code[2] = halfword_pair(0x000b0009);
        p[4]         = 0;
        isa_fetch_call((uintptr_t)sram_code, p);
        if (p[3] != 6) {
            return isa_case_failure("slot vector", forbidden[i], p[3], 6);
        }

        if (p[4] != 1) {
            return isa_case_failure("slot count", forbidden[i], p[4], 1);
        }

        if (p[1] != (uintptr_t)&sram_code[2]) {
            return isa_case_failure("slot saved PC", forbidden[i], p[1], (uintptr_t)&sram_code[2]);
        }
    }

    return 1;
}

int isa_test(void) {
    if (!isa_integer()) {
        return 0;
    }

    uart_puts("ISA integer and flags passed\n");
    if (!isa_addressing()) {
        return 0;
    }

    uart_puts("ISA addressing and control passed\n");
    if (!branches_and_traps()) {
        return 0;
    }

    uart_puts("ISA branch and trap passed\n");
    if (!atomics((uintptr_t)sram_code, (uintptr_t)&sram_atomic_word)) {
        return 0;
    }

    if (!atomics(0x80720000, 0x80721000)) {
        return 0;
    }

    uart_puts("ISA atomics passed (SRAM/SDRAM)\n");
    if (!instruction_fetch((uintptr_t)sram_code)) {
        return 0;
    }

    if (!instruction_fetch(0x80722000)) {
        return 0;
    }

    if (!discarded_fetch_fault()) {
        return 0;
    }

    uart_puts("ISA word fetch passed (SRAM/SDRAM)\n");
    if (isa_forward(isa_context)) {
        return failure("forwarding/branch/shift", 1, 0);
    }

    if (isa_pc_relative() != 0x13579bdf) {
        return failure("PC-relative delay slot", isa_pc_relative(), 0x13579bdf);
    }

    uart_puts("ISA forwarding passed\n");
    if (isa_mul_pipeline(isa_context)) {
        return failure("MUL/MAC interlock", 1, 0);
    }

    uart_puts("ISA multiply pipeline passed\n");
    if (!multiply()) {
        return 0;
    }

    uart_puts("ISA MAC saturation passed\n");
    if (!faults()) {
        return 0;
    }

    uart_puts("ISA exceptions passed\n");
    if (!removed_extensions()) {
        return 0;
    }

    uart_puts("ISA SH-2 illegal extensions passed\n");
    uart_puts("ISA regression tests passed\n");

    return 1;
}
