#include <stdint.h>

/* App */
#include "j2_core_control.h"
#include "j2_mailbox.h"
#include "j2_pio_regs.h"

#define SHARED ((volatile uint32_t *)J2_MEMORY_BASE)
#define LOCK   ((volatile uint8_t *)(J2_MEMORY_BASE + 8))

__asm__(".section .vectors,\"a\"\n.long _mixed_entry, " J2_TEST_STACK "\n.previous");

static uint32_t receive(unsigned core) {
    while (!mailbox_count(mailbox_status(J2_IPC_BASE, core))) {
    }

    return mailbox_receive(J2_IPC_BASE, core);
}

void mixed_entry(void) {
#if __BYTE_ORDER__ == __ORDER_BIG_ENDIAN__
    J2_PIO_DIR  = 255;
    J2_PIO_DATA = 1;
    SHARED[0] = UINT32_C(0x11223344);
    *LOCK     = 0;
    core_control_vector(J2_CORE_CONTROL_BASE, 1, 0x1000);
    for (uint32_t generation = 0; generation < 2; ++generation) {
        core_control_write(J2_CORE_CONTROL_BASE, 12);
        mailbox_send(J2_IPC_BASE, 1, UINT32_C(0xabcdef01) + generation);
        if (receive(0) != (UINT32_C(0x2468ace0) + generation)) {
            J2_PIO_DATA = 0xe1;
            break;
        }

        if (SHARED[1] != UINT32_C(0x04030201)) {
            J2_PIO_DATA = 0xe2;
            break;
        }

        core_control_write(J2_CORE_CONTROL_BASE, 14);
        if (generation == 1) {
            J2_PIO_DATA = 0x55;
        }
    }
#else
    uint32_t command = receive(1);
    uint32_t acquired;
    __asm__ volatile("tas.b @%1\n\tmovt %0" : "=r"(acquired) : "r"(LOCK) : "t", "memory");
    uint32_t generation = acquired ? 0 : 1;
    uint32_t reply      = UINT32_C(0x2468ace0) + generation;
    if (command != UINT32_C(0xabcdef01) + generation) {
        reply = 0;
    }

    if (SHARED[0] != UINT32_C(0x44332211)) {
        reply = 0;
    }

    SHARED[1] = UINT32_C(0x01020304);
    mailbox_send(J2_IPC_BASE, 0, reply);
#endif
    for (;;) {
    }
}
