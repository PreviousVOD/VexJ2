#include <stdint.h>

/* CoreMark */
#include "coremark.h"

/* App */
#include "j2_core_control.h"
#include "j2_mailbox.h"
#include "j2_pio_regs.h"
#include "j2_system_info.h"

#define WORKERS 3u
#define READY   0x100u
#define DONE    0x200u

extern volatile uint32_t cmt_overflows;
extern volatile ee_s32   seed4_volatile;

static uint32_t      vectors[WORKERS][2];
static uint32_t      stacks[WORKERS][512] __attribute__((aligned(8)));
static core_results *contexts[WORKERS];
static unsigned      launched;
static unsigned      completed;

static void fail(const char *reason) {
    ee_printf("ERROR! Quad CoreMark %s\n", reason);
    J2_PIO_DATA = 0xee;
    for (;;) {
    }
}

static void poll_delay(void) {
    /* Avoid saturating the peripheral BIU while another core is working. */
    for (unsigned n = 0; n < 128; ++n) {
        __asm__ volatile("nop");
    }
}

static uint32_t receive(unsigned bank) {
    for (;;) {
        uint32_t status = mailbox_status(J2_IPC_BASE, bank);

        if (status & J2_MAILBOX_OVERRUN) {
            fail("mailbox overrun");
        }

        if (mailbox_count(status)) {
            uint32_t word = mailbox_receive(J2_IPC_BASE, bank);
            __asm__ volatile("" ::: "memory");

            return word;
        }

        if (cmt_overflows > 3600) {
            fail("worker timeout");
        }

        poll_delay();
    }
}

static void worker_entry(void) {
    unsigned id = system_core_id();

    /* Only CPU0 initializes C storage, configures CMT, or owns the UART. */
    mailbox_send(J2_IPC_BASE, 0, READY | id);
    core_results *context = (core_results *)(uintptr_t)receive(id);
    iterate(context);
    __asm__ volatile("" ::: "memory");
    mailbox_send(J2_IPC_BASE, 0, DONE | id);
    for (;;) {
        __asm__ volatile("nop");
    }
}

void quad_coremark_init(void) {
    J2_PIO_DIR  = 255;
    J2_PIO_DATA = 1;
    if (system_info() != UINT32_C(0x00040000)) {
        fail("requires CPU0 of four-core hardware");
    }

    if (seed4_volatile <= 0) {
        fail("requires an explicit positive iteration count");
    }

    if (core_control_read(J2_CORE_CONTROL_BASE) != 14) {
        fail("workers must be held in reset at entry");
    }

    for (unsigned id = 0; id <= WORKERS; ++id) {
        if (mailbox_depth(J2_IPC_BASE, id) < WORKERS) {
            fail("mailbox too small");
        }

        if (mailbox_count(mailbox_status(J2_IPC_BASE, id))) {
            fail("mailbox not empty");
        }
    }
    for (unsigned id = 1; id <= WORKERS; ++id) {
        vectors[id - 1][0] = (uint32_t)worker_entry;
        vectors[id - 1][1] = (uint32_t)&stacks[id - 1][512];
        core_control_vector(J2_CORE_CONTROL_BASE, id, (uintptr_t)vectors[id - 1]);
    }
    __asm__ volatile("" ::: "memory");
    core_control_write(J2_CORE_CONTROL_BASE, 0);
    unsigned ready = 0;
    for (unsigned poll = 0; ready != 14; ++poll) {
        if (poll == 1000000) {
            fail("boot timeout");
        }

        uint32_t status = mailbox_status(J2_IPC_BASE, 0);
        if (status & J2_MAILBOX_OVERRUN) {
            fail("boot mailbox overrun");
        }

        if (mailbox_count(status) == 0) {
            poll_delay();
            continue;
        }

        uint32_t message = mailbox_receive(J2_IPC_BASE, 0);
        unsigned id      = message & 255u;
        if (id < 1) {
            fail("invalid boot identity");
        }

        if (id > WORKERS) {
            fail("invalid boot identity");
        }

        if (message != (READY | id)) {
            fail("invalid boot message");
        }

        if (ready & (1u << id)) {
            fail("duplicate boot message");
        }

        ready |= 1u << id;
    }
    ee_printf("Workers: CPU1 CPU2 CPU3; collector/timer/UART: CPU0\n");
    ee_printf("Contexts [0],[1],[2] map to CPU1,CPU2,CPU3\n");
#ifdef J2_COREMARK_DDR
    ee_printf("DDR worker entry: 0x%08lx; worker stacks: 0x%08lx\n", (unsigned long)worker_entry,
              (unsigned long)stacks);
#endif
}

ee_u8 core_start_parallel(core_results *res) {
    if (launched >= WORKERS) {
        fail("too many contexts");
    }

    unsigned id           = ++launched;
    contexts[id - 1]      = res;
    res->port.portable_id = id;
    __asm__ volatile("" ::: "memory");
    mailbox_send(J2_IPC_BASE, id, (uint32_t)res);

    return 0;
}

ee_u8 core_stop_parallel(core_results *res) {
    unsigned wanted = res->port.portable_id;
    while (!(completed & (1u << wanted))) {
        uint32_t message = receive(0);
        unsigned id      = message & 255u;

        if (id < 1) {
            fail("invalid completion identity");
        }

        if (id > WORKERS) {
            fail("invalid completion identity");
        }

        if (message != (DONE | id)) {
            fail("invalid completion message");
        }

        if (completed & (1u << id)) {
            fail("duplicate completion");
        }

        completed |= 1u << id;
    }
    __asm__ volatile("" ::: "memory");

    return 0;
}

void quad_coremark_fini(void) {
    if (completed != 14) {
        fail("missing completion");
    }

    for (unsigned id = 1; id <= WORKERS; ++id) {
        if (contexts[id - 1]->err) {
            fail("worker CRC mismatch");
        }
    }
    ee_printf("Quad CoreMark complete: CPU1-3 CRCs validated by CPU0\n");
    J2_PIO_DATA = 0x55;
}
