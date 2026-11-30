/* UART API */
#include "j2_mmio.h"
#include "j2_scif.h"

#ifndef J2_CLOCK_HZ
#define J2_CLOCK_HZ 32000000
#endif
#ifndef J2_UART_BAUD
#define J2_UART_BAUD 19200
#endif

/* Choose the smallest prescaler with a representable rounded BRR+1. */
#define J2_SCIF_RATE_N(scale) ((J2_CLOCK_HZ + (scale) * 1ULL * J2_UART_BAUD / 2) / ((scale) * 1ULL * J2_UART_BAUD))
#if J2_SCIF_RATE_N(32) <= 256
#define J2_SCIF_CKS 0
#elif J2_SCIF_RATE_N(128) <= 256
#define J2_SCIF_CKS 1
#elif J2_SCIF_RATE_N(512) <= 256
#define J2_SCIF_CKS 2
#else
#define J2_SCIF_CKS 3
#endif
#define J2_SCIF_SCALE (32 << (2 * J2_SCIF_CKS))
#define J2_SCIF_RATE  J2_SCIF_RATE_N(J2_SCIF_SCALE)
#if J2_SCIF_RATE < 1 || J2_SCIF_RATE > 256
#error Requested SCIF baud is outside the internal-clock range
#endif

static void wait_bit(uint32_t clocks) {
    /* Each volatile loop iteration costs at least one PCLK. Also covers the
     * baud-generator settling time and the final stop bit after TEND. */
    for (volatile uint32_t i = 0; i < clocks; ++i) {
    }
}

void uart_init(void) {
    if (J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) & J2_SCIF_SCR_TE) {
        while (!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & J2_SCIF_FSR_TEND)) {
        }
        uint32_t clocks =
            (32u << (2 * (J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSMR) & 3))) * (J2_REG8(J2_SCIF_BASE, J2_SCIF_SCBRR) + 1u);
        wait_bit(clocks);
    }

    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR)  = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSMR)  = J2_SCIF_CKS;
    J2_REG8(J2_SCIF_BASE, J2_SCIF_SCBRR)   = J2_SCIF_RATE - 1;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCEMR)  = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFCR)  = J2_SCIF_FCR_TFRST | J2_SCIF_FCR_RFRST;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFCR)  = J2_SCIF_FCR_TX_ZERO;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSPTR) = 0;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR)  = (uint16_t)~(J2_SCIF_FSR_RDF | J2_SCIF_FSR_DR | J2_SCIF_FSR_ERRORS);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCLSR)  = 0;
    wait_bit(J2_SCIF_SCALE * J2_SCIF_RATE);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCSCR) = J2_SCIF_SCR_TE | J2_SCIF_SCR_RE;
}

void uart_tx(uint8_t data) {
    while (!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & J2_SCIF_FSR_TDFE)) {
    }
    J2_REG8(J2_SCIF_BASE, J2_SCIF_SCFTDR) = data;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) = (uint16_t)~(J2_SCIF_FSR_TDFE | J2_SCIF_FSR_TEND);
}

#ifndef J2_UART_RX_IRQ
int uart_rx_failed(void) {
    if (J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & J2_SCIF_FSR_ERRORS) {
        return 1;
    }

    return (J2_REG16(J2_SCIF_BASE, J2_SCIF_SCLSR) & J2_SCIF_LSR_ORER) != 0;
}

int uart_try_rx(uint8_t *data) {
    if (uart_rx_failed()) {
        return -1;
    }

    if (!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFDR) & 255u)) {
        return 0;
    }

    *data                                 = J2_REG8(J2_SCIF_BASE, J2_SCIF_SCFRDR);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) = (uint16_t)~(J2_SCIF_FSR_RDF | J2_SCIF_FSR_DR);
    /* ER/BRK/ORER survive the pop, including errors arriving during it. */
    if (uart_rx_failed()) {
        return -1;
    }

    return 1;
}

void uart_rx_discard(void) {
    uint16_t control                      = J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFCR);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFCR) = control | J2_SCIF_FCR_RFRST;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFCR) = control & (uint16_t)~J2_SCIF_FCR_RFRST;
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) =
        (uint16_t)~(J2_SCIF_FSR_RDF | J2_SCIF_FSR_DR | J2_SCIF_FSR_ER | J2_SCIF_FSR_BRK);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCLSR) = (uint16_t)~J2_SCIF_LSR_ORER;
}

int uart_rx_ready(void) {
    uint16_t status = J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR);
    if (status & J2_SCIF_FSR_ERRORS) {
        /* Resume reception after an invalid/lost character. The loader's
         * checksum and timeout handle the incomplete packet. Preserve queued receive data. */
        J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) = (uint16_t)~(status & J2_SCIF_FSR_ERRORS);
    }

    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCLSR) = 0;

    while (J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFDR) & 255u) {
        if (!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & (J2_SCIF_FSR_FER | J2_SCIF_FSR_PER))) {
            return 1;
        }

        (void)J2_REG8(J2_SCIF_BASE, J2_SCIF_SCFRDR);
        J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) = (uint16_t)~(J2_SCIF_FSR_RDF | J2_SCIF_FSR_DR);
    }

    return 0;
}

uint8_t uart_rx(void) {
    while (!uart_rx_ready()) {
    }
    uint8_t data                          = J2_REG8(J2_SCIF_BASE, J2_SCIF_SCFRDR);
    J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) = (uint16_t)~(J2_SCIF_FSR_RDF | J2_SCIF_FSR_DR);

    return data;
}

#endif

void uart_puts(const char *text) {
    while (*text) {
        if (*text == '\n') {
            uart_tx('\r');
        }

        uart_tx(*text++);
    }
}

void uart_hex(uint32_t value, int digits) {
    int shift;
    for (shift = (digits - 1) * 4; shift >= 0; shift -= 4) {
        uint32_t nibble = (value >> shift) & 0xf;
        uart_tx(nibble < 10 ? '0' + nibble : 'a' + nibble - 10);
    }
}
