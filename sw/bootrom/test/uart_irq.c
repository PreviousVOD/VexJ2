#include <stdint.h>

/* App */
#include "irq_driver.h"
#include "j2_intc.h"
#include "j2_mmio.h"
#include "j2_scif.h"

/* Simulation-only rendezvous registers on the external data bus. No test hooks
 * are compiled into the receive driver or production loader. */
#define PHASE   J2_LE32(0x40000000)
#define RELEASE J2_LE32(0x40000004)
#define RESULT  J2_LE32(0x40000008)

static void mask(unsigned value) {
    __asm__ volatile("ldc %0, sr" : : "r"(value << 4) : "memory");
}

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
    uart_init();
    uart_rx_irq_start();
    /* Keep foreground busy while 512 bytes arrive into the 511-byte queue. */
    rendezvous(1);
    check(uart_rx_irq_failed(), 1);
    check(!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & J2_SCIF_FSR_ERRORS), 2);
    unsigned count = 0;
    while (uart_rx_ready()) {
        check(uart_rx() == (uint8_t)count, 3);
        ++count;
    }
    check(count == 511, 4);
    uart_rx_irq_discard();
    check(!uart_rx_irq_failed(), 5);

    /* Suppress service long enough to produce an actual hardware overrun. */
    mask(15);
    rendezvous(2);
    check((J2_REG16(J2_SCIF_BASE, J2_SCIF_SCLSR) & J2_SCIF_LSR_ORER) != 0, 6);
    mask(0);
    while (!uart_rx_irq_failed()) {
    }
    check(!uart_rx_ready(), 7);
    check(!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & (J2_SCIF_FSR_ERRORS | J2_SCIF_FSR_RDF)), 8);
    check(!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCLSR) & J2_SCIF_LSR_ORER), 19);
    uart_rx_irq_discard();

    /* Receive even parity, inject an incorrect parity bit while masked, then
     * verify that the normal ERI handler clears PER and rejects that byte. */
    mask(15);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSMR) = 0x20;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = J2_SCIF_SCR_TE | J2_SCIF_SCR_RE | J2_SCIF_SCR_RIE;
    rendezvous(3);
    check((J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & J2_SCIF_FSR_PER) != 0, 9);
    mask(0);
    while (!uart_rx_irq_failed()) {
    }
    check(!uart_rx_ready(), 10);
    check(!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & (J2_SCIF_FSR_ERRORS | J2_SCIF_FSR_RDF)), 11);
    uart_rx_irq_discard();

    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSMR) = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = J2_SCIF_SCR_TE | J2_SCIF_SCR_RE | J2_SCIF_SCR_RIE;
    rendezvous(4);
    check(!uart_rx_irq_failed(), 12);
    for (unsigned i = 0; i < 8; ++i) {
        check(uart_rx_ready(), 13);
        check(uart_rx() == 0xa0u + i, 14);
    }
    check(!uart_rx_ready(), 15);
    uart_rx_irq_stop();
    uint32_t sr;
    __asm__ volatile("stc sr, %0" : "=r"(sr));
    check((sr & 0xf0) == 0xf0, 16);
    check(!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) & J2_SCIF_SCR_RIE), 17);
    check(J2_INTC_ISER(0) == 0, 18);
    RESULT = 0x600d;
    for (;;) {
    }
}
