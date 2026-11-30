#include <stdint.h>

/* App */
#include "irq_driver.h"
#include "j2_cmt_regs.h"
#include "j2_i2c_regs.h"
#include "j2_intc.h"
#include "j2_mmio.h"
#include "j2_pio_regs.h"
#include "j2_scif.h"
#include "j2_spi_flash.h"

#define RESULT J2_PIO_DATA

static volatile unsigned timer_count;
static volatile unsigned pio_count;
static volatile uint32_t pio_flags;

#ifdef J2_I2C_BASE

/* The board fixture resolves both pins against pull-ups and has no target. */
static int i2c_test(void) {
    const uint8_t controller = J2_I2C_ICCR1_ICE | J2_I2C_ICCR1_MST | 15u;
    const uint8_t start      = J2_I2C_ICCR2_BBSY | J2_I2C_ICCR2_SDAOP;
    const uint8_t stop       = J2_I2C_ICCR2_SDAOP;
    J2_REG8(J2_I2C_BASE, J2_I2C_ICCR1) = controller | J2_I2C_ICCR1_TRS;
    J2_REG8(J2_I2C_BASE, J2_I2C_ICIER) = J2_I2C_ICIER_TIE;
    if (J2_INTC_ISPR(0) != J2_INTC_IRQ_MASK(J2_IRQ_I2C_TXI)) {
        return 1;
    }

    J2_REG8(J2_I2C_BASE, J2_I2C_ICIER) = J2_I2C_ICIER_TEIE | J2_I2C_ICIER_ACKE;
    J2_REG8(J2_I2C_BASE, J2_I2C_ICCR2) = start;
    J2_REG8(J2_I2C_BASE, J2_I2C_ICDRT) = 0xa1;
    while (!(J2_REG8(J2_I2C_BASE, J2_I2C_ICSR) & J2_I2C_ICSR_NACKF)) {
    }
    if (J2_INTC_ISPR(0) != J2_INTC_IRQ_MASK(J2_IRQ_I2C_TEI)) {
        return 1;
    }

    J2_REG8(J2_I2C_BASE, J2_I2C_ICIER) = J2_I2C_ICIER_NAKIE;
    if (J2_INTC_ISPR(0) != J2_INTC_IRQ_MASK(J2_IRQ_I2C_NAKI)) {
        return 1;
    }

    J2_REG8(J2_I2C_BASE, J2_I2C_ICSR)  = 0;
    J2_REG8(J2_I2C_BASE, J2_I2C_ICCR1) = controller | J2_I2C_ICCR1_RCVD;
    J2_REG8(J2_I2C_BASE, J2_I2C_ICIER) = J2_I2C_ICIER_RIE | J2_I2C_ICIER_ACKBT;
    (void)J2_REG8(J2_I2C_BASE, J2_I2C_ICDRR);
    while (!(J2_REG8(J2_I2C_BASE, J2_I2C_ICSR) & J2_I2C_ICSR_RDRF)) {
    }
    if (J2_INTC_ISPR(0) != J2_INTC_IRQ_MASK(J2_IRQ_I2C_RXI)) {
        return 1;
    }

    J2_REG8(J2_I2C_BASE, J2_I2C_ICIER) = J2_I2C_ICIER_STIE;
    J2_REG8(J2_I2C_BASE, J2_I2C_ICCR2) = stop;
    while (!(J2_REG8(J2_I2C_BASE, J2_I2C_ICSR) & J2_I2C_ICSR_STOP)) {
    }
    if (J2_REG8(J2_I2C_BASE, J2_I2C_ICDRR) != UINT8_MAX) {
        return 1;
    }

    if (J2_INTC_ISPR(0) != J2_INTC_IRQ_MASK(J2_IRQ_I2C_STPI)) {
        return 1;
    }

    J2_REG8(J2_I2C_BASE, J2_I2C_ICIER) = 0;
    J2_REG8(J2_I2C_BASE, J2_I2C_ICCR1) = 0;

    return 0;
}
#endif

static void __attribute__((interrupt_handler)) pio_isr(void) {
    uint32_t flags  = J2_PIO_ISR;
    pio_flags      |= flags;
    /* Exercise LE byte/halfword W1C lanes for pins 31 and 8. */
    J2_REG8(J2_PIO_BASE, 0x0f)  = (uint8_t)(flags >> 24);
    J2_REG16(J2_PIO_BASE, 0x0c) = (uint16_t)flags;
    (void)J2_PIO_ISR;
    ++pio_count;
}

static int pio_test(void) {
    const uint32_t pins                        = (UINT32_C(1) << 8) | (UINT32_C(1) << 31);
    J2_PIO_CR                                  = 0;
    J2_PIO_ISR                                 = UINT32_MAX;
    J2_REG16(J2_PIO_BASE, 0x12)                = 1; /* ICR0 pin 8, upper halfword. */
    J2_PIO_ICR(1)                              = J2_PIO_ICR_FIELD(31, J2_PIO_IRQ_RISING) | UINT32_C(0x5555);
    intc_set_priority(J2_IRQ_PIO, 9);
    intc_enable(J2_IRQ_PIO);
    __asm__ volatile("ldc %0, sr" : : "r"(0) : "memory");
    RESULT = 5;
    while (J2_PIO_ISR != pins) {
    }
    if (pio_count) {
        return 1;
    }

    if ((J2_PIO_DATA & (pins | UINT32_C(0x00ff0000))) != pins) {
        return 1;
    }

    J2_PIO_CR = J2_PIO_CR_IE;
    while (pio_count == 0) {
    }
    J2_PIO_CR = 0;
    if (pio_flags != pins) {
        return 2;
    }

    if (J2_PIO_ISR) {
        return 2;
    }

    RESULT = 6;
    while (J2_PIO_DATA & pins) {
    }
    J2_PIO_CR = J2_PIO_CR_IE;
    RESULT = 7;
    while (pio_count < 2) {
    }
    J2_PIO_CR = 0;
    intc_disable(J2_IRQ_PIO);
    if (pio_count != 2) {
        return 3;
    }

    if (J2_PIO_ISR) {
        return 3;
    }

    if (pio_flags != pins) {
        return 3;
    }

    return 0;
}

static void __attribute__((interrupt_handler)) timer_isr(void) {
    J2_CMT_CMSTR    = 0;
    J2_CMT_CMCSR(0) = J2_CMT_CKS_DIV8;
    (void)J2_CMT_CMCSR(0);
    ++timer_count;
}

extern int  intc_test(void);
extern void xip_cmt1_isr(void);
extern void xip_scif_eri_isr(void);
extern void xip_scif_rxi_isr(void);
extern void xip_scif_txi_isr(void);
extern void xip_scif_bri_isr(void);

static const uintptr_t vectors[64 + J2_INTC_SOURCE_COUNT]
    __attribute__((aligned(256))) = {[J2_VECTOR_CMT0]     = (uintptr_t)timer_isr,
                                     [J2_VECTOR_CMT1]     = (uintptr_t)xip_cmt1_isr,
                                     [J2_VECTOR_SCIF_ERI] = (uintptr_t)xip_scif_eri_isr,
                                     [J2_VECTOR_SCIF_RXI] = (uintptr_t)xip_scif_rxi_isr,
                                     [J2_VECTOR_SCIF_TXI] = (uintptr_t)xip_scif_txi_isr,
                                     [J2_VECTOR_SCIF_BRI] = (uintptr_t)xip_scif_bri_isr,
                                     [J2_VECTOR_PIO]      = (uintptr_t)pio_isr};

/* Linked with the production ROM startup and UART driver. */
void boot_main(void) {
    J2_REG8(J2_PIO_BASE, 0x04)                = 0xff; /* DIR low byte. */
    RESULT                                    = 1;
#ifdef J2_I2C_BASE
    if (i2c_test()) {
        RESULT = 0x55;
        for (;;) {
        }
    }

#endif
    /* Exercise the real flash driver's cache invalidation at the profile's
     * address, and SPI control readback without requiring a flash model. */
    flash_refresh_cache();
    J2_SPI_REG(J2_SPI_INTERRUPT_OFFSET) = 1;
    if ((J2_SPI_REG(J2_SPI_INTERRUPT_OFFSET) & 3) != 1) {
        RESULT = 0x55;
        for (;;) {
        }
    }

    J2_SPI_REG(J2_SPI_INTERRUPT_OFFSET) = 0;
    uart_init();
    uart_rx_irq_start();
    RESULT = 2;
    if (uart_rx() != 0x5a) {
        RESULT = 0x55;
        for (;;) {
        }
    }

    uart_rx_irq_stop();
    intc_reset();
    __asm__ volatile("ldc %0, vbr" : : "r"(vectors) : "memory");
    intc_set_priority(J2_IRQ_CMT0, 14);
    intc_enable(J2_IRQ_CMT0);
    J2_CMT_CMSTR    = 0;
    J2_CMT_CMCNT(0) = 0;
    J2_CMT_CMCOR(0) = 63;
    J2_CMT_CMCSR(0) = J2_CMT_CMIE | J2_CMT_CKS_DIV8;
    J2_CMT_CMSTR    = J2_CMT_STR(0);
    RESULT       = 3;
    __asm__ volatile("ldc %0, sr" : : "r"(0) : "memory");
    while (timer_count == 0) {
    }
    RESULT               = 4;
    int interrupt_result = intc_test();
    int pio_result       = interrupt_result == 0 ? pio_test() : 1;
    uart_tx('R');
    while (!(J2_REG16(J2_SCIF_BASE, J2_SCIF_SCFSR) & J2_SCIF_FSR_TEND)) {
    }
    RESULT = timer_count == 1 && interrupt_result == 0 && pio_result == 0 ? 0x77 : 0x55;
    for (;;) {
    }
}
