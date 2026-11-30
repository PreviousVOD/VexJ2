#ifndef J2_MAILBOX_H
#define J2_MAILBOX_H

#include <stdbool.h>
#include <stdint.h>

#include "j2_mmio.h"

/* App */
#include "j2_mailbox_regs.h"

/* The board supplies base; core must be less than the instantiated core count. */
static inline volatile uint32_t *mailbox_bank(uintptr_t base, unsigned core) {
    return (volatile uint32_t *)(base + core * J2_MAILBOX_STRIDE);
}

static inline void mailbox_configure(uintptr_t base, unsigned core, bool enable, unsigned watermark) {
    volatile uint32_t *bank  = mailbox_bank(base, core);
    uint32_t           value = ((uint32_t)watermark << J2_MAILBOX_WATERMARK_SHIFT) & J2_MAILBOX_WATERMARK_MASK;

    if (enable) {
        value |= J2_MAILBOX_IE;
    }

    J2_LE32(bank + J2_MAILBOX_CR_OFFSET / 4U) = value;
}

static inline uint32_t mailbox_status(uintptr_t base, unsigned core) {
    return J2_LE32(mailbox_bank(base, core) + J2_MAILBOX_SR_OFFSET / 4U);
}

static inline unsigned mailbox_count(uint32_t status) {
    return (status & J2_MAILBOX_COUNT_MASK) >> J2_MAILBOX_COUNT_SHIFT;
}

static inline unsigned mailbox_depth(uintptr_t base, unsigned core) {
    uint32_t control = J2_LE32(mailbox_bank(base, core) + J2_MAILBOX_CR_OFFSET / 4U);

    return (control & J2_MAILBOX_DEPTH_MASK) >> J2_MAILBOX_DEPTH_SHIFT;
}

/* A full FIFO drops this word and sets sticky SR.OVERRUN. COUNT is not a
 * reservation against other producers. Use software flow control for lossless
 * delivery; WDATA readback and SR.OVERRUN cannot acknowledge an individual sender.
 * Publish shared-memory payloads before notifying the receiver with this store. */
static inline void mailbox_send(uintptr_t base, unsigned destination, uint32_t word) {
    J2_LE32(mailbox_bank(base, destination) + J2_MAILBOX_WDATA_OFFSET / 4U) = word;
}

/* Peek at the newest accepted word, or zero when empty, without consuming it. */
static inline uint32_t mailbox_peek(uintptr_t base, unsigned core) {
    return J2_LE32(mailbox_bank(base, core) + J2_MAILBOX_WDATA_OFFSET / 4U);
}

/* Only the destination core consumes RDATA; serialize foreground/ISR consumers.
 * Always issue a word read: APB does not carry a read-size signal. Empty reads
 * return zero, so inspect COUNT to distinguish emptiness from a zero message. */
static inline uint32_t mailbox_receive(uintptr_t base, unsigned core) {
    return J2_LE32(mailbox_bank(base, core) + J2_MAILBOX_RDATA_OFFSET / 4U);
}

/* IF remains set while COUNT > WATERMARK. OVERRUN clears independently of COUNT. */
static inline void mailbox_acknowledge(uintptr_t base, unsigned core, uint32_t flags) {
    J2_LE32(mailbox_bank(base, core) + J2_MAILBOX_SR_OFFSET / 4U) = flags & (J2_MAILBOX_IF | J2_MAILBOX_OVERRUN);
}

#endif
