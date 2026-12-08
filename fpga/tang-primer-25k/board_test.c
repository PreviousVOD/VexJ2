#include <stdint.h>

/* App */
#include "board.h"
#include "j2_cmt_regs.h"
#include "j2_pio_regs.h"
#include "j2_scif.h"

#define RANK_BYTES (J2_MEMORY_BYTES / 2u)
#define RANK_WORDS (RANK_BYTES / sizeof(uint32_t))
#ifdef J2_SDRAM_FULL_TEST
#define PATTERN_WORDS RANK_WORDS
#else
#define PATTERN_WORDS 2048u
#endif

static int check(volatile uint32_t *word, uint32_t expected) {
    uint32_t actual = *word;
    if (actual != expected) {
        uart_puts("SDRAM fail at ");
        uart_hex((uintptr_t)word, 8);
        uart_puts(" expected ");
        uart_hex(expected, 8);
        uart_puts(" read ");
        uart_hex(actual, 8);
        uart_puts("\n");
        return 0;
    }

    return 1;
}

static uint32_t pattern(uintptr_t addr) {
    return 0x5aa5c33cu ^ addr ^ (addr >> 16);
}

static int test_sdram(void) {
    // Keep distinct live words at every address bit and both rank endpoints.
    for (unsigned rank = 0; rank < 2; ++rank) {
        volatile uint32_t *ram = (volatile uint32_t *)(J2_MEMORY_BASE + rank * RANK_BYTES);
        ram[0]                 = pattern((uintptr_t)ram);
        for (unsigned i = 1; i < RANK_WORDS; i <<= 1) {
            ram[i] = pattern((uintptr_t)&ram[i]);
        }
        ram[RANK_WORDS - 1] = pattern((uintptr_t)&ram[RANK_WORDS - 1]);
    }

    // Leave SDRAM idle for over one complete 64 ms refresh window.
    J2_CMT_CMCNT(0) = 0;
    J2_CMT_CMCOR(0) = 0xffff;
    J2_CMT_CMCSR(0) = J2_CMT_CKS_DIV32;
    J2_CMT_CMSTR    = J2_CMT_STR(0);
    while (J2_CMT_CMCNT(0) < (J2_CLOCK_HZ == 32000000 ? 65000u : 52000u)) {
    }
    J2_CMT_CMSTR = 0;

    for (unsigned rank = 0; rank < 2; ++rank) {
        volatile uint32_t *ram = (volatile uint32_t *)(J2_MEMORY_BASE + rank * RANK_BYTES);
        if (!check(ram, pattern((uintptr_t)ram))) {
            return 0;
        }

        for (unsigned i = 1; i < RANK_WORDS; i <<= 1) {
            if (!check(&ram[i], pattern((uintptr_t)&ram[i]))) {
                return 0;
            }
        }
        if (!check(&ram[RANK_WORDS - 1], pattern((uintptr_t)&ram[RANK_WORDS - 1]))) {
            return 0;
        }

#ifdef J2_SDRAM_FULL_TEST
        uart_puts("Full-rank write/read at ");
        uart_hex((uintptr_t)ram, 8);
        uart_puts("\n");
#endif
        // Cross column, bank and row boundaries with nonrepeating word data.
        for (unsigned i = 0; i < PATTERN_WORDS; ++i) {
            ram[i] = 0x9e3779b9u * i + rank;
        }
        for (unsigned i = 0; i < PATTERN_WORDS; ++i) {
            if (!check(&ram[i], 0x9e3779b9u * i + rank)) {
                return 0;
            }
        }

        volatile uint8_t  *bytes    = (volatile uint8_t *)ram;
        volatile uint16_t *halves   = (volatile uint16_t *)ram;
        uint32_t           expected = 0x12345678;
        ram[0]                      = expected;
        for (unsigned lane = 0; lane < 4; ++lane) {
            uint8_t value                = 0xa0u + lane;
            bytes[lane]                  = value;
            ((uint8_t *)&expected)[lane] = value;
            if (!check(ram, expected)) {
                return 0;
            }
        }
        for (unsigned lane = 0; lane < 2; ++lane) {
            unsigned shift = 16 * lane;
#if __BYTE_ORDER__ == __ORDER_BIG_ENDIAN__
            shift = 16 - shift;
#endif
            halves[lane] = 0xbeef;
            expected     = (expected & ~(0xffffu << shift)) | (0xbeefu << shift);
            if (!check(ram, expected)) {
                return 0;
            }
        }

        // mov #imm,r0; rts; nop. Halfword stores use the active CPU byte order.
        halves[0]          = 0xe05a + rank;
        halves[1]          = 0x000b;
        halves[2]          = 0x0009;
        int (*entry)(void) = (int (*)(void))(uintptr_t)ram;
        if (entry() != (int)(0x5a + rank)) {
            uart_puts("SDRAM instruction fetch failed at ");
            uart_hex((uintptr_t)ram, 8);
            uart_puts("\n");
            return 0;
        }
    }

    return 1;
}

void xip_main(void) {
    uart_init();
    J2_PIO_DIR  = 0xffu << 8;
    J2_PIO_DATA = 0x01u << 8;
    uart_puts("VexJ2 SDRAM test\n");
    if (!test_sdram()) {
        J2_PIO_DATA = 0x80u << 8;

        return;
    }

    J2_PIO_DATA = 0x55u << 8;
    uart_puts("SDRAM passed: 2 x 32 MiB\n");
}
