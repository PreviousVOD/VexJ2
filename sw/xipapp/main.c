#include <stdint.h>

/* App */
#include "j2_cmt_regs.h"
#include "j2_i2c_regs.h"
#include "j2_intc.h"
#include "j2_mmio.h"
#include "j2_scif.h"
#include "j2_xip_cache_regs.h"

#define LITTLE_ENDIAN_CPU (__BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__)
#define SDRAM_BASE        0x80000000
#define SDRAM_EXEC_BASE   0x80700000

extern void sdram_test_function(void);
extern int  isa_test(void);
extern int  intc_test(void);

static int cache_test(void) {
    static const uint32_t words[16] __attribute__((section(".rodata.xip_probe"), aligned(32))) = {
        0x10203040, 0x11213141, 0x12223242, 0x13233343, 0x14243444, 0x15253545, 0x16263646, 0x17273747,
        0x18283848, 0x19293949, 0x1a2a3a4a, 0x1b2b3b4b, 0x1c2c3c4c, 0x1d2d3d4d, 0x1e2e3e4e, 0x1f2f3f4f};
    unsigned pass, index;
    for (pass = 0; pass < 4; ++pass) {
        for (index = 0; index < 16; ++index) {
            uint32_t                 expected = 0x10203040U + index * 0x01010101U;
            const volatile uint32_t *word     = words + index;
            /* The probe stays in flash for every execution mode. In XIP mode the
             * invalidate also competes with instruction fetches.
             */
            if (pass & 1) {
                J2_REG8(J2_XIP_CACHE_CONTROL_BASE, J2_XIP_CACHE_CONTROL_OFFSET) = J2_XIP_CACHE_INVALIDATE;
            } else {
                J2_XIP_CACHE_CONTROL = J2_XIP_CACHE_INVALIDATE;
            }

            if (J2_XIP_CACHE_CONTROL & ~(uint32_t)J2_XIP_CACHE_BUSY) {
                return 0;
            }

            if (*word != expected) {
                return 0;
            }

            if (*(const volatile uint8_t *)word != (LITTLE_ENDIAN_CPU ? (expected & 0xff) : (expected >> 24))) {
                return 0;
            }

            if (*((const volatile uint16_t *)word + 1) !=
                (LITTLE_ENDIAN_CPU ? (expected >> 16) : (expected & 0xffff))) {
                return 0;
            }

            J2_XIP_CACHE_CONTROL = 0; /* Writing zero does not invalidate. */
            if (*word != expected) {
                return 0;
            }
        }
    }

    return 1;
}

static int sdram_test(void) {
    static const uint32_t offsets[] = {0, 4, 8, 12, 0x400, 0x1000, 0x2000, 0x4000};
    volatile uint32_t    *memory    = (volatile uint32_t *)SDRAM_BASE;
    uint32_t              index;

    for (index = 0; index < sizeof(offsets) / sizeof(offsets[0]); ++index) {
        *(volatile uint32_t *)(SDRAM_BASE + offsets[index]) = 0x5a5a0000 | index;
    }
    for (index = 0; index < sizeof(offsets) / sizeof(offsets[0]); ++index) {
        if (*(volatile uint32_t *)(SDRAM_BASE + offsets[index]) != (0x5a5a0000 | index)) {
            return 0;
        }
    }

    memory[16]                             = 0x11223344;
    *(volatile uint8_t *)(SDRAM_BASE + 65) = 0xaa;
    if (memory[16] != (LITTLE_ENDIAN_CPU ? 0x1122aa44 : 0x11aa3344)) {
        return 0;
    }

    *(volatile uint16_t *)(SDRAM_BASE + 66) = 0xbeef;
    if (memory[16] != (LITTLE_ENDIAN_CPU ? 0xbeefaa44 : 0x11aabeef)) {
        return 0;
    }

    memory[16] = 0xc001d00d;
    if (memory[16] != 0xc001d00d) {
        return 0;
    }

    {
        volatile uint32_t *destination = (volatile uint32_t *)SDRAM_EXEC_BASE;
        const uint32_t    *source      = (const uint32_t *)sdram_test_function;
        int (*function)(int, int)      = (int (*)(int, int))SDRAM_EXEC_BASE;
        destination[0]                 = source[0];
        destination[1]                 = source[1];

        return function(77, 42) == 119;
    }
}

#define TIMER_COUNT (*(volatile uint32_t *)0x80710000)

/* The two registers share an APB word; subword writes must preserve each other. */
static int apb_test(void) {
    uintptr_t          pair = J2_CMT_CMCNT_ADDRESS(0);
    unsigned           index;

#ifdef J2_I2C_BASE
    const uintptr_t filter = J2_I2C_BASE + J2_I2C_NF2CYC;
    J2_REG8(filter, 0)     = 1;
    J2_REG8(filter, 3)     = 0;
    if (J2_LE32(filter) != 1u) {
        return 0;
    }

    J2_REG8(filter, 0) = 0;
    if (J2_LE32(filter) != 0u) {
        return 0;
    }

#endif
    J2_CMT_CMSTR    = 0;
    J2_CMT_CMCSR(0) = 0;
    J2_LE32(pair) = 0x44332211;
    for (index = 0; index < 4; ++index) {
        if (J2_REG8(pair, index) != (0x11U * (index + 1))) {
            return 0;
        }
    }

    if (J2_CMT_CMCNT(0) != 0x2211) {
        return 0;
    }

    if (J2_CMT_CMCOR(0) != 0x4433) {
        return 0;
    }

    for (index = 0; index < 4; ++index) {
        uint32_t shift  = index * 8;
        uint32_t before = J2_LE32(pair);
        J2_REG8(pair, index) = 0xa0 + index;
        if (J2_LE32(pair) != ((before & ~(0xffU << shift)) | ((0xa0U + index) << shift))) {
            return 0;
        }
    }

    J2_CMT_CMCNT(0) = 0xbeef;
    if (J2_LE32(pair) != 0xa3a2beef) {
        return 0;
    }

    J2_CMT_CMCOR(0) = 0x1234;
    if (J2_LE32(pair) != 0x1234beef) {
        return 0;
    }

    J2_REG8(J2_CMT_CMSTR_ADDRESS, 1) = 1;
    if (J2_CMT_CMSTR != 0) {
        return 0;
    }

    J2_REG8(J2_CMT_CMSTR_ADDRESS, 0) = J2_CMT_STR(0);
    if (J2_CMT_CMSTR != J2_CMT_STR(0)) {
        return 0;
    }

    J2_CMT_CMSTR    = 0;
    J2_CMT_CMCOR(0) = UINT16_MAX;
    J2_CMT_CMCNT(0) = 0;

    return 1;
}

static void timer_set_mask(uint32_t mask) {
    uint32_t status;
    __asm__ volatile("stc sr, %0" : "=r"(status));
    status = (status & ~0xf0U) | ((mask & 0xfU) << 4);
    __asm__ volatile("ldc %0, sr" : : "r"(status));
}

static int cmt_test(void) {
    volatile uint32_t wait;

    timer_set_mask(15);
    intc_set_priority(J2_IRQ_CMT0, 14);
    intc_enable(J2_IRQ_CMT0);
    J2_CMT_CMSTR    = 0;
    J2_CMT_CMCSR(0) = J2_CMT_CMIE | J2_CMT_CKS_DIV32;
    J2_CMT_CMCNT(0) = 0;
    TIMER_COUNT  = 0;
    J2_CMT_CMCOR(0) = 63;
    J2_CMT_CMSTR    = J2_CMT_STR(0);
    for (wait = 0; wait < 100000 && !(J2_CMT_CMCSR(0) & J2_CMT_CMF); ++wait) {
    }
    if (!(J2_CMT_CMCSR(0) & J2_CMT_CMF)) {
        return 1;
    }

    if (TIMER_COUNT != 0) {
        return 1;
    }

    timer_set_mask(0);
    for (wait = 0; wait < 100000 && TIMER_COUNT == 0; ++wait) {
    }
    if (TIMER_COUNT != 1) {
        return 2;
    }

    if (J2_CMT_CMCSR(0) & J2_CMT_CMF) {
        return 2;
    }

    J2_CMT_CMCOR(0) = 127;
    J2_CMT_CMCNT(0) = 0;
    J2_CMT_CMSTR    = J2_CMT_STR(0);
    for (wait = 0; wait < 100000 && TIMER_COUNT == 1; ++wait) {
    }
    if (TIMER_COUNT != 2) {
        return 3;
    }

    J2_CMT_CMCOR(0) = 4999;
    J2_CMT_CMCNT(0) = 0;
    J2_CMT_CMSTR    = J2_CMT_STR(0);
    __asm__ volatile("sleep" ::: "memory");
    if (TIMER_COUNT != 3) {
        return 4;
    }

    timer_set_mask(15);
    J2_CMT_CMCSR(0) = 0;
    /* Channel 1 polling remains independent of CMT0 interrupt service. */
    J2_CMT_CMCSR(1) = J2_CMT_CKS_DIV512;
    J2_CMT_CMCNT(1) = 0;
    J2_CMT_CMCOR(1) = 7;
    J2_CMT_CMSTR    = J2_CMT_STR(1);
    for (wait = 0; wait < 100000 && !(J2_CMT_CMCSR(1) & J2_CMT_CMF); ++wait) {
    }
    if (!(J2_CMT_CMCSR(1) & J2_CMT_CMF)) {
        return 5;
    }

    J2_CMT_CMSTR    = 0;
    J2_CMT_CMCOR(1) = UINT16_MAX;
    J2_CMT_CMCSR(1) = J2_CMT_CMF | J2_CMT_CKS_DIV512;
    if (!(J2_CMT_CMCSR(1) & J2_CMT_CMF)) {
        return 5;
    }

    J2_CMT_CMCSR(1) = J2_CMT_CKS_DIV512;
    if (J2_CMT_CMCSR(1) & J2_CMT_CMF) {
        return 5;
    }

    J2_CMT_CMCNT(0) = 0;
    J2_CMT_CMCNT(1) = 0;
    intc_disable(J2_IRQ_CMT0);

    return 0;
}

static volatile uint32_t startup_data = 0x13579bdf;
static volatile uint32_t startup_bss[2];

void xip_main(void) {
    int cmt_result;
    uart_init();
    intc_reset();
    if (startup_data != 0x13579bdf || startup_bss[0] || startup_bss[1]) {
        uart_puts("Startup initialization failed\n");
        for (;;) {
        }
    }

    startup_data   ^= 0xffffffffu;
    startup_bss[0]  = 0x12345678;
    if (startup_data != 0xeca86420 || startup_bss[0] != 0x12345678) {
        uart_puts("Startup writable data failed\n");
        for (;;) {
        }
    }

    uart_puts("Startup initialization passed\n");
    volatile uint32_t       native_word  = 0x11223344;
    const volatile uint8_t *native_bytes = (const volatile uint8_t *)&native_word;
    uart_puts("SRAM bytes at increasing addresses: ");
    for (unsigned i = 0; i < sizeof(native_word); ++i) {
        uart_hex(native_bytes[i], 2);
    }

    uart_tx('\n');
    if (!apb_test()) {
        uart_puts("APB4 subword tests failed\n");
        for (;;) {
        }
    }

    uart_puts("APB4 subword tests passed\n");
    if (!cache_test()) {
        uart_puts("XIP cache tests failed\n");
        for (;;) {
        }
    }

    uart_puts("XIP cache tests passed\n");
    if (!sdram_test()) {
        uart_puts("SDRAM tests failed\n");
        for (;;) {
        }
    }

    uart_puts("SDRAM tests passed\n");
    cmt_result = cmt_test();
    if (cmt_result) {
        uart_puts("CMT tests failed: ");
        uart_hex(cmt_result, 1);
        uart_tx(' ');
        uart_hex(J2_CMT_CMCSR(0), 4);
        uart_tx(' ');
        uart_hex(TIMER_COUNT, 8);
        uart_tx(' ');
        uart_hex(J2_CMT_CMCNT(0), 4);
        uart_tx('\n');
        for (;;) {
        }
    }

    uart_puts("CMT tests passed\n");
    int intc_result = intc_test();
    if (intc_result) {
        uart_puts("INTC tests failed: ");
        uart_hex((uint32_t)intc_result, 2);
        uart_tx('\n');
        for (;;) {
        }
    }

    uart_puts("INTC tests passed\n");
    if (!isa_test()) {
        for (;;) {
        }
    }

    uart_puts("XIP CPU tests passed\n");
    for (;;) {
    }
}
