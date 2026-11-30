#include <stdint.h>

/* App */
#include "j2_cmt_regs.h"
#include "j2_intc.h"
#include "j2_mmio.h"
#include "j2_scif.h"

#ifndef J2_SCIF_CAPACITY
#error Hardware test requires the expected SCIF capacity
#endif

static void fail(unsigned code) {
    uart_init();
    uart_puts("SCIF FAIL ");
    uart_hex(code, 4);
    uart_puts("\n");
    for (;;) {
    }
}

static void check(int condition, unsigned code) {
    if (!condition) {
        fail(code);
    }
}

static void wait_flag(unsigned reg, uint16_t mask, unsigned code) {
    uint16_t previous = J2_CMT_CMCNT(0);
    uint32_t elapsed  = 0;
    while (!(J2_REG16(J2_SCIF_BASE, reg) & mask)) {
        uint16_t now   = J2_CMT_CMCNT(0);
        elapsed      += (uint16_t)(now - previous);
        previous      = now;
        if (elapsed > (J2_CLOCK_HZ / 512u) * 10u) {
            fail(code);
        }
    }
}

static void drain_tx(void) {
    wait_flag(J2_SCIF_SCFSR, J2_SCIF_FSR_TEND, 1);
    /* TEND indicates the final stop bit; let it finish before disabling TE. */
    for (volatile unsigned i = 0; i < J2_CLOCK_HZ / J2_UART_BAUD; ++i) {
    }
}

static unsigned receive_count(void) {
    return J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFDR) & 255u;
}

static void check_irq(unsigned irq, unsigned code) {
    check((J2_INTC_ISPR(irq / 32u) & J2_INTC_IRQ_MASK(irq)) != 0, code);
}

void xip_main(void) {
    uart_init();
    intc_reset();
    J2_CMT_CMSTR    = 0;
    J2_CMT_CMCNT(0) = 0;
    J2_CMT_CMCOR(0) = 65535;
    J2_CMT_CMCSR(0) = J2_CMT_CKS_DIV512;
    J2_CMT_CMSTR    = J2_CMT_STR(0);
    uart_puts("SCIF capacity ");
    uart_hex(J2_SCIF_CAPACITY, 4);
    uart_puts("\nSCIF TX BEGIN\n");
    drain_tx();
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = J2_SCIF_SCR_RE;
    for (unsigned i = 0; i < J2_SCIF_CAPACITY; ++i) {
        J2_REG8(J2_SCIF_BASE, J2_SCIF_SCFTDR) = 'A' + i % 26;
    }
    check((J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFDR) >> 8) == J2_SCIF_CAPACITY, 2);
    J2_REG8(J2_SCIF_BASE, J2_SCIF_SCFTDR) = '!';
    check((J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFDR) >> 8) == J2_SCIF_CAPACITY, 3);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) = (uint16_t)~J2_SCIF_FSR_TDFE;
    check(!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & J2_SCIF_FSR_TDFE), 4);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = J2_SCIF_SCR_TE | J2_SCIF_SCR_RE | J2_SCIF_SCR_TIE;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) = (uint16_t)~(J2_SCIF_FSR_TDFE | J2_SCIF_FSR_TEND);
    drain_tx();
    check((J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFDR) >> 8) == 0, 5);
    check_irq(J2_IRQ_SCIF_TXI, 6);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = J2_SCIF_SCR_TE | J2_SCIF_SCR_RE | J2_SCIF_SCR_RIE;
    uart_puts("\nSCIF TX PASS\n");

    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFCR) = 0xf0; /* RX=ceil(7N/8), TX=empty. */
    uart_puts("SCIF RX FULL\n");
    wait_flag(J2_SCIF_SCLSR, J2_SCIF_LSR_ORER, 7);
    check(receive_count() == J2_SCIF_CAPACITY, 8);
    check_irq(J2_IRQ_SCIF_RXI, 9);
    check_irq(J2_IRQ_SCIF_BRI, 10);
    for (unsigned i = 0; i < J2_SCIF_CAPACITY; ++i) {
        check(J2_REG8(J2_SCIF_BASE, J2_SCIF_SCFRDR) == (uint8_t)(0x20 + i), 11);
    }
    check(receive_count() == 0, 12);
    check(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCLSR) & J2_SCIF_LSR_ORER, 13);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCLSR) = 0xffff;
    check(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCLSR) & J2_SCIF_LSR_ORER, 14);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCLSR) = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) = (uint16_t)~(J2_SCIF_FSR_RDF | J2_SCIF_FSR_DR);
    uart_puts("SCIF RX FULL PASS\nSCIF RX SHORT\n");
#if J2_SCIF_CAPACITY > 1
    wait_flag(J2_SCIF_SCFSR, J2_SCIF_FSR_DR, 15);
    check(!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & J2_SCIF_FSR_RDF), 16);
#else
    wait_flag(J2_SCIF_SCFSR, J2_SCIF_FSR_RDF, 15);
#endif
    check(receive_count() == 1, 17);
    check_irq(J2_IRQ_SCIF_RXI, 18);
    check(J2_REG8(J2_SCIF_BASE, J2_SCIF_SCFRDR) == 0x6d, 19);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) = (uint16_t)~(J2_SCIF_FSR_RDF | J2_SCIF_FSR_DR);
    check(!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & (J2_SCIF_FSR_RDF | J2_SCIF_FSR_DR)), 20);
    uart_puts("SCIF RX SHORT PASS\nSCIF RX PARITY\n");
    drain_tx();
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR)  = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSMR) |= 0x20; /* Host sends 8N1: 0x03's stop bit becomes bad even parity. */
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR)  = J2_SCIF_SCR_TE | J2_SCIF_SCR_RE | J2_SCIF_SCR_REIE;
    wait_flag(J2_SCIF_SCFSR, J2_SCIF_FSR_ER, 21);
    check(receive_count() == 1, 22);
    check((J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & 0xf004) == 0x1004, 23);
    check_irq(J2_IRQ_SCIF_ERI, 24);
    check(J2_REG8(J2_SCIF_BASE, J2_SCIF_SCFRDR) == 3, 25);
    check(!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & 0xf004), 26);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR)  = (uint16_t)~(J2_SCIF_FSR_ER | J2_SCIF_FSR_RDF | J2_SCIF_FSR_DR);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR)  = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSMR) &= (uint16_t)~0x20;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR)  = J2_SCIF_SCR_TE | J2_SCIF_SCR_RE;
    uart_puts("SCIF RX PARITY PASS\nSCIF FIFO tests passed\n");
    for (;;) {
    }
}
