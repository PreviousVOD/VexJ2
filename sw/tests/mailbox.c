#include <assert.h>
#include <stdint.h>

/* App */
#include "mailbox.h"

/* Register-address/encoding test, not an emulation of FIFO side effects. */
int main(void) {
    uint32_t  registers[32 * 4] = {0};
    uintptr_t base              = (uintptr_t)registers;

    for (unsigned core = 0; core < 32; ++core) {
        volatile uint32_t *bank = &registers[core * 4];

        assert(mailbox_bank(base, core) == bank);
        bank[0] = UINT32_C(15) << 27;
        assert(mailbox_depth(base, core) == 15);
        mailbox_configure(base, core, true, 9);
        assert(bank[0] == UINT32_C(0x91));
        mailbox_configure(base, core, false, 31);
        assert(bank[0] == UINT32_C(0xf0));
        bank[1] = UINT32_C(0xa3);
        assert(mailbox_status(base, core) == UINT32_C(0xa3));
        assert(mailbox_count(mailbox_status(base, core)) == 10);
        mailbox_send(base, core, UINT32_C(0x80000000) | core);
        assert(bank[2] == (UINT32_C(0x80000000) | core));
        assert(mailbox_peek(base, core) == bank[2]);
        bank[3] = UINT32_C(0x76543210) | core;
        assert(mailbox_receive(base, core) == bank[3]);
        mailbox_acknowledge(base, core, J2_MAILBOX_IF);
        assert(bank[1] == 1);
        mailbox_acknowledge(base, core, J2_MAILBOX_OVERRUN);
        assert(bank[1] == 2);
        mailbox_acknowledge(base, core, UINT32_MAX);
        assert(bank[1] == 3);
    }

    return 0;
}
