#include <stdint.h>

/* App */
#include "j2_cmt_regs.h"
#include "j2_core_control.h"
#include "j2_intc.h"
#include "j2_mailbox.h"
#include "j2_pio_regs.h"
#include "j2_system_info.h"
#ifdef J2_QUAD_BOOT_UART
#include "j2_scif.h"
#endif

/* Small ROM-resident bring-up test. CPU0 initializes BSS; workers enter directly
 * through private vector tables and must not run the common C startup. */
static volatile uint32_t tables[3][2];
static uint32_t          stacks[3][256] __attribute__((aligned(8)));
static volatile uint32_t observed_sp[3];
static volatile uint32_t counter;
static volatile uint8_t  lock;

#define TIMER_IRQS (J2_INTC_IRQ_MASK(J2_IRQ_CMT0) | J2_INTC_IRQ_MASK(J2_IRQ_CMT1))

static void fail(unsigned code) {
    J2_PIO_DATA = 0xe0 | code;
#ifdef J2_QUAD_BOOT_UART
    uart_puts("Quad boot failed: ");
    uart_hex(code, 2);
    uart_tx('\n');
#endif
    for (;;) {
    }
}

static void check_shared_interrupts(uint32_t enabled) {
    for (unsigned timeout = 0; timeout < 1000; ++timeout) {
        if ((J2_INTC_ISPR(0) & TIMER_IRQS) != TIMER_IRQS) {
            continue;
        }

        if ((J2_INTC_ISER(0) & TIMER_IRQS) != enabled) {
            fail(15);
        }

        return;
    }

    fail(14);
}

static void increment(volatile uint32_t *value, volatile uint8_t *mutex) {
    uint32_t acquired;

    do {
        __asm__ volatile("tas.b @%1\n\tmovt %0" : "=r"(acquired) : "r"(mutex) : "t", "memory");
    } while (!acquired);

    *value += 1;
    __asm__ volatile("" ::: "memory");
    *mutex = 0;
}

static void worker(unsigned id, unsigned generation) {
    uint32_t sp;

    /* Shared requests must be visible, but CPU0's enables must stay private.
     * Repeat this check after local reset while the peripheral stays pending. */
    check_shared_interrupts(0);
    __asm__ volatile("mov r15,%0" : "=r"(sp));
    observed_sp[id - 1] = sp;
    mailbox_send(J2_IPC_BASE, 0, (generation << 8) | id);
    for (;;) {
        if (mailbox_count(mailbox_status(J2_IPC_BASE, id)) == 0) {
            continue;
        }

        uint32_t command = mailbox_receive(J2_IPC_BASE, id);

        if (command == 1) {
            for (unsigned n = 0; n < 16; ++n) {
                increment(&counter, &lock);
                increment((volatile uint32_t *)(J2_MEMORY_BASE + 0x100), (volatile uint8_t *)(J2_MEMORY_BASE + 0x104));
            }
            mailbox_send(J2_IPC_BASE, 0, 0x200 | id);
        }
    }
}

static void worker_entry(void) {
    worker(system_core_id(), 1);
}

static void restarted_entry(void) {
    worker(system_core_id(), 3);
}

static void collect(unsigned wanted, unsigned generation) {
    unsigned seen = 0;

    for (unsigned timeout = 0; timeout < 200000; ++timeout) {
        uint32_t status = mailbox_status(J2_IPC_BASE, 0);

        if (status & J2_MAILBOX_OVERRUN) {
            fail(1);
        }

        if (mailbox_count(status) == 0) {
            continue;
        }

        uint32_t message = mailbox_receive(J2_IPC_BASE, 0);
        unsigned id      = message & 255;

        if (id < 1) {
            fail(2);
        }

        if (id > 3) {
            fail(3);
        }

        if ((message >> 8) != generation) {
            fail(4);
        }

        if (seen & (1U << id)) {
            fail(5);
        }

        seen |= 1U << id;
        if (seen == wanted) {
            return;
        }
    }
    fail(6);
}

void boot_main(void) {
#ifdef J2_QUAD_BOOT_UART
    uart_init();
#endif
    J2_PIO_DIR  = 255;
    J2_PIO_DATA = 1;
    if (system_info() != UINT32_C(0x00040000)) {
        fail(13);
    }

    if (core_control_read(J2_CORE_CONTROL_BASE) != 14) {
        fail(7);
    }

    /* Keep both shared timer requests asserted across worker release/reset.
     * CPU0 alone enables CMT0; SR.I remains 15 throughout this polling test. */
    J2_CMT_CMSTR = 0;
    for (unsigned channel = 0; channel < 2; ++channel) {
        J2_CMT_CMCNT(channel) = 0;
        J2_CMT_CMCOR(channel) = 1;
        J2_CMT_CMCSR(channel) = J2_CMT_CMIE | J2_CMT_CKS_DIV8;
    }
    intc_enable(J2_IRQ_CMT0);
    J2_CMT_CMSTR = J2_CMT_STR(0) | J2_CMT_STR(1);
    check_shared_interrupts(J2_INTC_IRQ_MASK(J2_IRQ_CMT0));

    for (unsigned core = 1; core < 4; ++core) {
        tables[core - 1][0] = (uint32_t)worker_entry;
        tables[core - 1][1] = (uint32_t)&stacks[core - 1][256];
        core_control_vector(J2_CORE_CONTROL_BASE, core, (uintptr_t)tables[core - 1]);
    }
    /* Core 2 boots through the real external-memory bridge. */
    ((volatile uint32_t *)J2_MEMORY_BASE)[0] = tables[1][0];
    ((volatile uint32_t *)J2_MEMORY_BASE)[1] = tables[1][1];
    core_control_vector(J2_CORE_CONTROL_BASE, 2, J2_MEMORY_BASE);
    *(volatile uint32_t *)(J2_MEMORY_BASE + 0x100) = 0;
    *(volatile uint32_t *)(J2_MEMORY_BASE + 0x104) = 0;
    core_control_write(J2_CORE_CONTROL_BASE, 12);
    collect(2, 1);
    core_control_write(J2_CORE_CONTROL_BASE, 0);
    collect(12, 1);
    for (unsigned core = 1; core < 4; ++core) {
        if (observed_sp[core - 1] < (uint32_t)&stacks[core - 1][0]) {
            fail(8);
        }

        if (observed_sp[core - 1] >= (uint32_t)&stacks[core - 1][256]) {
            fail(9);
        }

        mailbox_send(J2_IPC_BASE, core, 1);
    }
    for (unsigned n = 0; n < 16; ++n) {
        increment(&counter, &lock);
        increment((volatile uint32_t *)(J2_MEMORY_BASE + 0x100), (volatile uint8_t *)(J2_MEMORY_BASE + 0x104));
    }
    collect(14, 2);
    if (counter != 64) {
        fail(10);
    }

    if (*(volatile uint32_t *)(J2_MEMORY_BASE + 0x100) != 64) {
        fail(11);
    }

    /* Workers now poll their APB mailboxes. Reset must drain those accesses. */
    core_control_write(J2_CORE_CONTROL_BASE, 14);
    tables[0][0] = (uint32_t)restarted_entry;
    core_control_write(J2_CORE_CONTROL_BASE, 12);
    collect(2, 3);
    core_control_write(J2_CORE_CONTROL_BASE, 0);
    collect(12, 1);
    if (counter != 64) {
        fail(12);
    }

    J2_PIO_DATA = 0x55;
#ifdef J2_QUAD_BOOT_UART
    uart_puts("Quad boot tests passed: shared IRQs, private enables, TAS and worker reset\n");
#endif
    for (;;) {
    }
}
