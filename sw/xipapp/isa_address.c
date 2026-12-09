#include <stdint.h>

/* App */
#include "isa.h"

extern void isa_memory_op(const uint16_t *code, uint32_t *registers);
extern int  isa_control(uint32_t *scratch);

enum address_mode { INDIRECT, UPDATE, INDEX, DISPLACEMENT, GBR_DISPLACEMENT };
struct transfer {
    uint16_t          store, load;
    uint8_t           size, data_reg;
    enum address_mode mode;
};

static const struct transfer transfers[] = {
    {0x2120, 0x6210, 1, 2, INDIRECT},
    {0x2121, 0x6211, 2, 2, INDIRECT},
    {0x2122, 0x6212, 4, 2, INDIRECT},
    {0x2124, 0x6214, 1, 2, UPDATE},
    {0x2125, 0x6215, 2, 2, UPDATE},
    {0x2126, 0x6216, 4, 2, UPDATE},
    {0x0124, 0x021c, 1, 2, INDEX},
    {0x0125, 0x021d, 2, 2, INDEX},
    {0x0126, 0x021e, 4, 2, INDEX},
    {0x8013, 0x8413, 1, 0, DISPLACEMENT},
    {0x8113, 0x8513, 2, 0, DISPLACEMENT},
    {0x1123, 0x5213, 4, 2, DISPLACEMENT},
    {0xc003, 0xc403, 1, 0, GBR_DISPLACEMENT},
    {0xc103, 0xc503, 2, 0, GBR_DISPLACEMENT},
    {0xc203, 0xc603, 4, 0, GBR_DISPLACEMENT},
};

static uint16_t         code[4] __attribute__((aligned(4))) = {0, 0x000b, 0x0009};
static volatile uint8_t bytes[64] __attribute__((aligned(4)));

static void run(uint16_t opcode, uint32_t *regs) {
    code[0] = opcode;
    isa_memory_op(code, regs);
}

static uint8_t native_byte(uint32_t value, unsigned size, unsigned offset) {
#if __BYTE_ORDER__ == __ORDER_BIG_ENDIAN__
    offset = size - 1 - offset;
#else
    (void)size;
#endif
    return value >> (8 * offset);
}

int isa_addressing(void) {
    const uint32_t  value   = 0x89abcdef;
    const uintptr_t address = (uintptr_t)&bytes[32];
    for (unsigned i = 0; i < sizeof(transfers) / sizeof(transfers[0]); ++i) {
        const struct transfer *c    = &transfers[i];
        unsigned               size = c->size;
        uint32_t               base = address;
        if (c->mode == DISPLACEMENT) {
            base -= 3 * size;
        }

        if (c->mode == INDEX) {
            base -= 8;
        }

        if (c->mode == GBR_DISPLACEMENT) {
            base = (uintptr_t)bytes;
        }

        uintptr_t gbr     = c->mode == GBR_DISPLACEMENT ? address - 3 * size : (uintptr_t)bytes;
        uint32_t  regs[5] = {8, base, 0, gbr, 0};
        for (unsigned j = 0; j < sizeof(bytes); ++j) {
            bytes[j] = 0x55;
        }
        regs[c->data_reg] = value;
        if (c->mode == UPDATE) {
            regs[1] += size;
        }

        run(c->store, regs);
        if (regs[1] != base) {
            return isa_case_failure("store address", c->store, regs[1], base);
        }

        for (unsigned j = 0; j < sizeof(bytes); ++j) {
            uint8_t expected = 0x55;
            if (j >= 32 && j < 32 + size) {
                expected = native_byte(value, size, j - 32);
            }

            if (bytes[j] != expected) {
                return isa_case_failure("store lane", c->store, bytes[j], expected);
            }
        }
        regs[c->data_reg] = 0;
        run(c->load, regs);
        uint32_t result = size == 1 ? 0xffffffef : size == 2 ? 0xffffcdef : value;
        if (regs[c->data_reg] != result) {
            return isa_case_failure("load", c->load, regs[c->data_reg], result);
        }

        uint32_t final_base = c->mode == UPDATE ? base + size : base;
        if (regs[1] != final_base) {
            return isa_case_failure("load address", c->load, regs[1], final_base);
        }

        if (c->mode == UPDATE) {
            /* Both operands are R1. Store its original value; a load replaces it. */
            regs[1]        = address + size;
            uint16_t store = c->store - 0x10;
            run(store, regs);
            for (unsigned j = 0; j < size; ++j) {
                uint8_t expected = native_byte(address + size, size, j);
                if (bytes[32 + j] != expected) {
                    return isa_case_failure("aliased store", store, bytes[32 + j], expected);
                }
                bytes[32 + j] = native_byte(value, size, j);
            }

            if (regs[1] != address) {
                return isa_case_failure("aliased decrement", store, regs[1], address);
            }

            uint16_t load = c->load - 0x100;
            run(load, regs);
            if (regs[1] != result) {
                return isa_case_failure("aliased postincrement", load, regs[1], result);
            }
        }
    }

    /* All four byte-immediate GBR forms use R0 as a byte index. TST.B
     * leaves memory alone. The other three preserve T and adjacent lanes. */
    static const struct {
        uint16_t opcode;
        uint8_t  old, result, t;
    } logical[] = {
        {0xcc80, 0x7f, 0x7f, 1}, {0xcc80, 0xff, 0xff, 0}, {0xcd81, 0xc3, 0x81, 1},
        {0xce81, 0xc3, 0x42, 1}, {0xcf81, 0x42, 0xc3, 1},
    };
    for (unsigned i = 0; i < sizeof(logical) / sizeof(logical[0]); ++i) {
        uint32_t regs[5] = {3, 0, 0, (uintptr_t)bytes, 0};
        bytes[2]         = 0x12;
        bytes[3]         = logical[i].old;
        bytes[4]         = 0x34;
        run(logical[i].opcode, regs);
        if (bytes[3] != logical[i].result) {
            return isa_case_failure("GBR byte", logical[i].opcode, bytes[3], logical[i].result);
        }

        if ((regs[4] & 1) != logical[i].t) {
            return isa_case_failure("GBR byte T", logical[i].opcode, regs[4] & 1, logical[i].t);
        }

        uint16_t guards = ((uint16_t)bytes[2] << 8) | bytes[4];
        if (guards != 0x1234) {
            return isa_case_failure("GBR byte neighbors", logical[i].opcode, guards, 0x1234);
        }
    }

    uint32_t scratch[2];
    int      control = isa_control(scratch);
    if (control) {
        return isa_case_failure("control transfer", (uint16_t)control, control, 0);
    }

    return 1;
}
