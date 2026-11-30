#include <stdint.h>

/* App */
#include "j2_intc.h"
#include "j2_mmio.h"
#include "j2_scif.h"

/* Simulation-only rendezvous registers; production polling has no hooks. */
#define PHASE   J2_LE32(0x40000000)
#define RELEASE J2_LE32(0x40000004)
#define RESULT  J2_LE32(0x40000008)

static void check(int condition, unsigned code) {
    if (!condition) {
        RESULT = code;
        for (;;) {
        }
    }
}

static void rendezvous(unsigned phase) {
    PHASE = phase;
    while (RELEASE != phase) {
    }
}

void boot_main(void) {
    uint8_t data;
    uart_init();
    uint32_t sr;
    __asm__ volatile("stc sr, %0" : "=r"(sr));
    check((sr & 0xf0) == 0xf0, 1);
    check(J2_INTC_ISER(0) == 0, 2);
    check(!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) & (J2_SCIF_SCR_RIE | J2_SCIF_SCR_REIE | J2_SCIF_SCR_TIE)), 3);
    check(uart_try_rx(&data) == 0, 4);
    /* Leave RX unserviced until the host overflows the four-byte FIFO. */
    rendezvous(1);
    check(uart_try_rx(&data) == -1, 5);
    check(uart_rx_failed(), 6);
    uart_rx_discard();
    check(!uart_rx_failed(), 7);
    check(uart_try_rx(&data) == 0, 8);

    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSMR) = 0x20;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = J2_SCIF_SCR_TE | J2_SCIF_SCR_RE;
    rendezvous(2);
    check(uart_try_rx(&data) == -1, 9);
    check(uart_rx_failed(), 10);
    uart_rx_discard();
    check(!uart_rx_failed(), 11);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSMR) = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = J2_SCIF_SCR_TE | J2_SCIF_SCR_RE;

    /* A full loader page arrives continuously while foreground code polls. */
    PHASE = 3;
    for (unsigned i = 0; i < 256; ++i) {
        int received;
        do {
            received = uart_try_rx(&data);
        } while (received == 0);
        check(received == 1, 12);
        check(data == (uint8_t)i, 13);
    }
    check(!uart_rx_failed(), 14);
    check(uart_try_rx(&data) == 0, 15);
    check(J2_INTC_ISER(0) == 0, 16);
    check(!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) & (J2_SCIF_SCR_RIE | J2_SCIF_SCR_REIE | J2_SCIF_SCR_TIE)), 17);
    RESULT = 0x600d;
    for (;;) {
    }
}
