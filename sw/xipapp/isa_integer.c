#include <stdint.h>

/* App */
#include "isa.h"

/* Each word runs as the first halfword of an SRAM subroutine. R0 is Rn and
 * R1 is Rm. The harness records the result and the complete architectural SR
 * before any comparison can change T. I=15 and S=1 stay set throughout. */
struct integer_case {
    uint16_t opcode;
    uint16_t flags_in;
    uint32_t n;
    uint32_t m;
    uint32_t result;
    uint16_t flags_out;
};

static const struct integer_case integer_cases[] = {
    /* opcode, initial M/Q/T, Rn, Rm, final Rn, final M/Q/T */
    {0xe080, 1, 0, 0, 0xffffff80, 1},          /* MOV #-128,R0 */
    {0x6013, 1, 0, 0x87654321, 0x87654321, 1}, /* MOV R1,R0 */
    {0x7001, 1, 0xffffffff, 0, 0, 1},          /* ADD #1,R0 */
    {0x301c, 0, 0x7fffffff, 1, 0x80000000, 0}, /* ADD */
    {0x301e, 1, 0xffffffff, 0, 0, 1},          /* ADDC carry in/out */
    {0x301e, 0, 1, 2, 3, 0},
    {0x301f, 0, 0x7fffffff, 1, 0x80000000, 1}, /* ADDV */
    {0x301f, 1, 1, 0xffffffff, 0, 0},
    {0x3018, 1, 0, 2, 0xfffffffe, 1}, /* SUB */
    {0x301a, 1, 0, 0, 0xffffffff, 1}, /* SUBC borrow in/out */
    {0x301a, 1, 3, 1, 1, 0},
    {0x301b, 0, 0x80000000, 1, 0x7fffffff, 1}, /* SUBV */
    {0x301b, 1, 3, 1, 2, 0},
    {0x601b, 1, 0, 2, 0xfffffffe, 1}, /* NEG */
    {0x601a, 1, 0, 0, 0xffffffff, 1}, /* NEGC */
    {0x601a, 0, 1, 0, 0, 0},
    {0x4010, 0, 1, 0, 0, 1}, /* DT */
    {0x4010, 1, 0, 0, 0xffffffff, 0},
    {0x8880, 0, 0xffffff80, 0, 0xffffff80, 1}, /* CMP/EQ sign-extends imm */
    {0x8880, 1, 0x80, 0, 0x80, 0},
    {0x3010, 0, 7, 7, 7, 1},                   /* CMP/EQ */
    {0x3012, 0, 0xffffffff, 1, 0xffffffff, 1}, /* CMP/HS unsigned */
    {0x3012, 0, 1, 1, 1, 1},
    {0x3016, 1, 1, 1, 1, 0}, /* CMP/HI unsigned */
    {0x3016, 0, 0x80000000, 1, 0x80000000, 1},
    {0x3013, 1, 0xffffffff, 1, 0xffffffff, 0}, /* CMP/GE signed */
    {0x3013, 0, 1, 1, 1, 1},
    {0x3017, 1, 1, 1, 1, 0}, /* CMP/GT signed */
    {0x3017, 0, 0, 0x80000000, 0, 1},
    {0x4011, 0, 0, 0, 0, 1},                            /* CMP/PZ */
    {0x4015, 1, 0, 0, 0, 0},                            /* CMP/PL */
    {0x201c, 0, 0x12345678, 0xab34cdef, 0x12345678, 1}, /* CMP/STR */
    {0x201c, 1, 0x12345678, 0x78563412, 0x12345678, 0},
    {0x2019, 1, 0xf0, 0xcc, 0xc0, 1},                   /* AND */
    {0x201b, 1, 0xf0, 0xcc, 0xfc, 1},                   /* OR */
    {0x201a, 1, 0xf0, 0xcc, 0x3c, 1},                   /* XOR */
    {0x6017, 1, 0, 0xff00, 0xffff00ff, 1},              /* NOT */
    {0x2018, 0, 0xf0, 0x0f, 0xf0, 1},                   /* TST */
    {0xc980, 1, 0xffffff81, 0, 0x80, 1},                /* AND #imm */
    {0xcb80, 1, 0x1200, 0, 0x1280, 1},                  /* OR #imm */
    {0xca80, 1, 0xff81, 0, 0xff01, 1},                  /* XOR #imm */
    {0xc880, 1, 0x180, 0, 0x180, 0},                    /* TST #imm */
    {0x6018, 1, 0, 0x1234abcd, 0x1234cdab, 1},          /* SWAP.B */
    {0x6019, 1, 0, 0x1234abcd, 0xabcd1234, 1},          /* SWAP.W */
    {0x201d, 1, 0x12345678, 0xabcdef01, 0xef011234, 1}, /* XTRCT */
    {0x601c, 1, 0, 0xabcdef81, 0x81, 1},                /* EXTU.B */
    {0x601d, 1, 0, 0xabcdef81, 0xef81, 1},              /* EXTU.W */
    {0x601e, 1, 0, 0x1234ff81, 0xffffff81, 1},          /* EXTS.B */
    {0x601f, 1, 0, 0x1234ef81, 0xffffef81, 1},          /* EXTS.W */
    {0x4000, 0, 0x80000001, 0, 2, 1},                   /* SHLL */
    {0x4020, 0, 0x80000001, 0, 2, 1},                   /* SHAL */
    {0x4001, 0, 0x80000001, 0, 0x40000000, 1},          /* SHLR */
    {0x4021, 0, 0x80000001, 0, 0xc0000000, 1},          /* SHAR */
    {0x4008, 1, 0x80000001, 0, 4, 1},                   /* SHLL2 */
    {0x4018, 1, 0x80000001, 0, 0x100, 1},               /* SHLL8 */
    {0x4028, 1, 0x80000001, 0, 0x10000, 1},             /* SHLL16 */
    {0x4009, 1, 0x80000001, 0, 0x20000000, 1},          /* SHLR2 */
    {0x4019, 1, 0x80000001, 0, 0x800000, 1},            /* SHLR8 */
    {0x4029, 1, 0x80000001, 0, 0x8000, 1},              /* SHLR16 */
    {0x4004, 0, 0x80000001, 0, 3, 1},                   /* ROTL */
    {0x4005, 0, 3, 0, 0x80000001, 1},                   /* ROTR */
    {0x4024, 1, 1, 0, 3, 0},                            /* ROTCL */
    {0x4025, 1, 2, 0, 0x80000001, 0},                   /* ROTCR */
    {0x0008, 0x301, 7, 0, 7, 0x300},                    /* CLRT */
    {0x0018, 0x300, 7, 0, 7, 0x301},                    /* SETT */
    {0x0029, 0x301, 7, 0, 1, 0x301},                    /* MOVT */
    {0x0009, 0x301, 7, 0, 7, 0x301},                    /* NOP */
    {0x0019, 0x301, 7, 0, 7, 0},                        /* DIV0U */
    {0x2017, 0, 0x80000000, 1, 0x80000000, 0x101},      /* DIV0S Q/M/T */
    {0x2017, 0, 1, 0xffffffff, 1, 0x201},
    {0x2017, 1, 0xffffffff, 0xffffffff, 0xffffffff, 0x300},
};

static uint16_t code[4] __attribute__((aligned(4)));
extern void     isa_execute(const uint16_t *code, uint32_t n, uint32_t m, uint32_t *state);

static void execute(uint16_t opcode, uint32_t n, uint32_t m, uint32_t sr, uint32_t *state) {
    code[0]  = opcode;
    code[1]  = 0x000b; /* RTS */
    code[2]  = 0x0009; /* delay slot */
    state[0] = sr;
    isa_execute(code, n, m, state);
}

int isa_integer(void) {
    uint32_t state[6];
    for (unsigned i = 0; i < sizeof(integer_cases) / sizeof(integer_cases[0]); ++i) {
        const struct integer_case *c = &integer_cases[i];
        execute(c->opcode, c->n, c->m, 0xf2u | c->flags_in, state);
        if (state[1] != c->result) {
            return isa_case_failure("Rn", c->opcode, state[1], c->result);
        }

        if (state[2] != (0xf2u | c->flags_out)) {
            return isa_case_failure("SR", c->opcode, state[2], 0xf2u | c->flags_out);
        }

        if (state[5] != c->m) {
            return isa_case_failure("Rm", c->opcode, state[5], c->m);
        }
    }

    /* DIV1 shifts in the old T. The initial Q/M select add or subtract.
     * The unsigned carry/borrow toggles the new Q according to previous M. */
    for (unsigned q = 0; q < 2; ++q) {
        for (unsigned m = 0; m < 2; ++m) {
            for (unsigned t = 0; t < 2; ++t) {
                static const uint32_t dividends[] = {0, 3, 0x7fffffff, 0x80000001, 0xffffffff};
                for (unsigned i = 0; i < sizeof(dividends) / sizeof(dividends[0]); ++i) {
                    uint32_t n       = dividends[i];
                    uint32_t shifted = (n << 1) | t;
                    uint32_t result  = q == m ? shifted - 3u : shifted + 3u;
                    unsigned carry   = q == m ? shifted < 3u : result < shifted;
                    unsigned new_q   = (n >> 31) ^ carry ^ m;
                    uint32_t sr      = 0xf2 | (m << 9) | (new_q << 8) | (new_q == m);
                    execute(0x3014, n, 3, 0xf2 | (m << 9) | (q << 8) | t, state);
                    if (state[1] != result) {
                        return isa_case_failure("DIV1 Rn", 0x3014, state[1], result);
                    }

                    if (state[2] != sr) {
                        return isa_case_failure("DIV1 SR", 0x3014, state[2], sr);
                    }
                }
            }
        }
    }

    static const struct {
        uint16_t opcode;
        uint32_t n, m, high, low;
    } products[] = {
        {0x0028, 0, 0, 0, 0},                                     /* CLRMAC */
        {0x0017, 0x80000001, 2, 0xffffffff, 2},                   /* MUL.L */
        {0x201e, 0xfffffffe, 0xffff0003, 0xffffffff, 0x2fffa},    /* MULU.W */
        {0x201f, 0xfffffffe, 0xffff0003, 0xffffffff, 0xfffffffa}, /* MULS.W */
        {0x3015, 0xfffffffe, 3, 2, 0xfffffffa},                   /* DMULU.L */
        {0x301d, 0xfffffffe, 3, 0xffffffff, 0xfffffffa},          /* DMULS.L */
    };
    for (unsigned i = 0; i < sizeof(products) / sizeof(products[0]); ++i) {
        execute(products[i].opcode, products[i].n, products[i].m, 0xf3, state);
        if (state[3] != products[i].high) {
            return isa_case_failure("MACH", products[i].opcode, state[3], products[i].high);
        }

        if (state[4] != products[i].low) {
            return isa_case_failure("MACL", products[i].opcode, state[4], products[i].low);
        }

        if (state[2] != 0xf3) {
            return isa_case_failure("multiply SR", products[i].opcode, state[2], 0xf3);
        }
    }

    /* Identical MAC pointers read consecutive operands, incrementing twice.
     * From -1, 2 * 3 produces +5. Word saturation leaves MACH alone. */
    static const uint16_t words[] = {2, 3};
    static const uint32_t longs[] = {2, 3};
    for (unsigned word = 0; word < 2; ++word) {
        uint16_t  opcode  = word ? 0x411f : 0x011f;
        uintptr_t operand = word ? (uintptr_t)words : (uintptr_t)longs;
        uintptr_t end     = operand + (word ? sizeof(words) : sizeof(longs));
        for (unsigned s = 0; s < 2; ++s) {
            execute(opcode, 0, operand, 0xf0 | (s << 1), state);
            uint32_t high = word && s ? UINT32_MAX : 0;
            if (state[3] != high) {
                return isa_case_failure("aliased MAC MACH", opcode, state[3], high);
            }

            if (state[4] != 5) {
                return isa_case_failure("aliased MAC MACL", opcode, state[4], 5);
            }

            if (state[5] != end) {
                return isa_case_failure("aliased MAC address", opcode, state[5], end);
            }
        }
    }

    return 1;
}
