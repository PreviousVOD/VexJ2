#include <assert.h>
#include <stdint.h>

/* App */
#include "j2_mailbox.h"

/* Register-address/encoding test, not an emulation of FIFO side effects. */
int main(void) {
    uint32_t  registers[32 * 4] = {0};
    uintptr_t base              = (uintptr_t)registers;

    for (unsigned core = 0; core < 32; ++core) {
        volatile uint32_t *bank = &registers[core * 4];

        assert(mailbox_bank(base, core) == bank);
        J2_LE32(bank + 0) = UINT32_C(15) << 27;
        assert(mailbox_depth(base, core) == 15);
        mailbox_configure(base, core, true, 9);
        assert(J2_LE32(bank + 0) == UINT32_C(0x91));
        mailbox_configure(base, core, false, 31);
        assert(J2_LE32(bank + 0) == UINT32_C(0xf0));
        J2_LE32(bank + 1) = UINT32_C(0xa3);
        assert(mailbox_status(base, core) == UINT32_C(0xa3));
        assert(mailbox_count(mailbox_status(base, core)) == 10);
        mailbox_send(base, core, UINT32_C(0x80000000) | core);
        assert(J2_LE32(bank + 2) == (UINT32_C(0x80000000) | core));
        assert(mailbox_peek(base, core) == J2_LE32(bank + 2));
        const uint8_t *sent = (const uint8_t *)&registers[core * 4 + 2];
        assert(sent[0] == core && sent[1] == 0 && sent[2] == 0 && sent[3] == 0x80);
        J2_LE32(bank + 3) = UINT32_C(0x76543210) | core;
        assert(mailbox_receive(base, core) == J2_LE32(bank + 3));
        mailbox_acknowledge(base, core, J2_MAILBOX_IF);
        assert(J2_LE32(bank + 1) == 1);
        mailbox_acknowledge(base, core, J2_MAILBOX_OVERRUN);
        assert(J2_LE32(bank + 1) == 2);
        mailbox_acknowledge(base, core, UINT32_MAX);
        assert(J2_LE32(bank + 1) == 3);
    }

    return 0;
}
