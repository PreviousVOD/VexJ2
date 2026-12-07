#include <stdint.h>

/* App */
#include "board.h"
#include "j2_pio_regs.h"
#include "j2_scif.h"

/* Keep the LED state in SRAM so the visible sequence also exercises startup data copying. */
static volatile uint32_t pattern = 1;

static int test_ddr(void) {
    volatile uint32_t *const ram   = (volatile uint32_t *)J2_MEMORY_BASE;
    const uint32_t           words = J2_MEMORY_BYTES / sizeof(*ram);

    /* Write all address probes first, so a missing address bit aliases two live words. */
    ram[0] = 0xa55a1234u;
    for (uint32_t offset = 1; offset < words; offset <<= 1) {
        ram[offset] = 0x5aa5c33cu ^ offset;
    }
    ram[words - 1] = 0x01234567u;
    for (uint32_t offset = 1; offset < words; offset <<= 1) {
        if (ram[offset] != (0x5aa5c33cu ^ offset)) {
            return 0;
        }
    }
    if (ram[0] != 0xa55a1234u) {
        return 0;
    }
    if (ram[words - 1] != 0x01234567u) {
        return 0;
    }

    /* Check each byte strobe and both halfword strobes against untouched lanes. */
    volatile uint8_t  *bytes  = (volatile uint8_t *)ram;
    volatile uint16_t *halves = (volatile uint16_t *)ram;
    for (unsigned lane = 0; lane < 4; ++lane) {
        bytes[lane] = (uint8_t)(0x11u * (lane + 1));
    }
#if __BYTE_ORDER__ == __ORDER_BIG_ENDIAN__
    const uint32_t packed = 0x11223344u;
#else
    const uint32_t packed = 0x44332211u;
#endif
    if (ram[0] != packed) {
        return 0;
    }
    for (unsigned lane = 0; lane < 2; ++lane) {
        uint16_t neighbor = halves[lane ^ 1];
        halves[lane]      = 0xabcd;
        if (halves[lane] != 0xabcd || halves[lane ^ 1] != neighbor) {
            return 0;
        }
    }

    for (uint32_t i = 0; i < 1024; ++i) {
        ram[i] = i * 0x9e3779b9u;
    }
    for (uint32_t i = 0; i < 1024; ++i) {
        if (ram[i] != i * 0x9e3779b9u) {
            return 0;
        }
    }
    return 1;
}

void boot_main(void) {
    uart_init();
    uart_puts("ATK DDR3 calibration\n");
    unsigned timeout = J2_CLOCK_HZ / 8;
    while (!(J2_PIO_DATA & J2_DDR_CALIB_DONE) && --timeout) {
    }
    if (!timeout) {
        uart_puts("DDR3 calibration timeout\n");
        return;
    }
    if (!test_ddr()) {
        uart_puts("DDR3 memory test failed\n");
        return;
    }
    uart_puts("DDR3 memory test passed\n");
    J2_PIO_DIR = 0x0f;
    for (;;) {
        J2_PIO_DATA    = pattern;
        uint32_t count = 200000;
        __asm__ volatile("1: dt %0\n\tbf 1b" : "+r"(count) : : "t");
        uint32_t current = pattern;
        pattern          = (current == 8) ? 1 : current << 1;
    }
}
