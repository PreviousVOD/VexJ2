# Banked IPC FIFO mailbox

Status: peripheral and software helpers implemented, 2026-11-21.
Integrated into the [quad-core target](wukong-quad.md); physical-board validation remains pending.
The standalone and bus-level tests below remain part of the quad-core regression.

## Composition and address map

`j2.periph.J2Mailbox` is one APB4 peripheral behind the existing shared
peripheral matrix and BIU. It contains one FIFO of 32-bit messages, one CR,
one SR and one interrupt output per core. Configure `coreCount` and FIFO depth
at elaboration; defaults are four cores and depth four. The specified level field requires
`1 <= fifoDepth <= 15` for an exact occupancy count. Messages carry no hardware sender ID.

The quad SoC defines `ipcBase` and exposes it to firmware as `J2_IPC_BASE`, provisionally `0x40008000`, and a 4 KiB aperture.
Core N's bank begins at `ipcBase + 0x10*N`. Four cores occupy the first 64 bytes;
unused banks/offsets read zero and ignore writes. The 0x10 stride is part of the
register ABI, not a board-dependent setting. Reserve room for up to 32 core banks
in the aperture.

| Bank-relative offset | Register | Read | Write |
|---|---|---|---|
| `0x0` | CR | Interrupt enable, trigger watermark and configured depth | Update enable/watermark; depth is RO |
| `0x4` | SR | Interrupt/overrun flags and current FIFO count | Both flags are W1C; count is RO |
| `0x8` | WDATA | Last successfully enqueued word, or zero if empty; no side effect | Enqueue one 32-bit message |
| `0xc` | RDATA | Return and dequeue oldest word; local CPU only by software convention | Ignored |

Bit assignments:

| Register | Bits | Field | Reset / behavior |
|---|---|---|---|
| CR | 0 | IE | RW, reset 0 |
| CR | 7:4 | WATERMARK | RW, reset 0; literal count threshold |
| CR | 31:27 | DEPTH | RO, elaboration-time FIFO capacity |
| SR | 0 | IF | Sticky interrupt flag, W1C, reset 0 |
| SR | 1 | OVERRUN | Sticky dropped-write flag, W1C, reset 0 |
| SR | 7:4 | COUNT | RO, occupied FIFO words, reset 0 |
| CR/SR | Other bits | Reserved | Read zero, ignore writes |

The watermark field permits 0–15. A programmed watermark at or above FIFO
capacity never meets the trigger condition; it is read back unchanged. The
initial configuration uses zero. DEPTH is the configured capacity, not the live
occupancy. Although its five-bit field can represent 31, SR.COUNT can represent
only 0–15. Reject elaboration-time depths above 15 rather than wrapping or
saturating COUNT. Supporting depth 16 or greater would require widening SR.COUNT
or specifying a different count encoding; neither is part of this layout.

## Interrupt semantics

The trigger comparison is strictly **COUNT > WATERMARK**, not greater-or-equal:

| WATERMARK | First count that triggers |
|---|---|
| 0 | 1 |
| 1 | 2 |
| 3 | 4 |

An empty FIFO does not set IF with watermark zero. IF records the condition
independently of IE; IE gates the local IRQ. W1C behavior is set-dominant:

```text
condition = COUNT_next > WATERMARK_next
IF_next   = condition OR (IF AND NOT clear_IF)
IRQ       = IE AND IF
```

Use committed post-access occupancy and configuration when computing the flag.
IF stays asserted while occupancy is above the watermark, even if software
writes W1C. After draining to COUNT <= WATERMARK, W1C clears it. Falling below
the watermark alone does not clear a sticky flag. Thus an empty FIFO can retain
an earlier IF until acknowledged, but emptiness never creates a new event.

Clearing IF does not pop a message. Reading RDATA does not implicitly acknowledge
IF. The ISR drains enough data, then writes one to SR.IF; new traffic above the
watermark prevents clearing or sets the flag again. With watermark greater than
zero, remaining words below/equal to the watermark can require polling; there
is no receive timeout. Use watermark zero for prompt delivery.

The quad board routes IRQ[N] only to core N's private INTC source named IPC. INTC
masking and CR.IE do not discard data or clear SR.IF. Clearing INTC ICPR alone
does not acknowledge the peripheral flag. CR/SR are clocked in the SoC domain.

## Software ownership of RDATA

The peripheral is globally addressed so peers can write each other's WDATA.
Software guarantees that only the destination core consumes its RDATA; there
is no hardware caller check, HMASTER sideband or additional AHB access guard.
Any core can technically access every bank. Software normally also leaves CR
configuration and SR acknowledgement to the receiving core.

Software must use aligned word reads for RDATA. APB cannot distinguish a
translated byte/halfword read, which would also dequeue a full word. This width
contract is enforced by the driver, not by hardware filtering. CR/SR/WDATA reads
have no side effects.

## FIFO and APB behavior

The BIU serializes competing producers. Each full-strobe WDATA write with space available pushes one
complete word; each successful nonempty RDATA read returns and pops the oldest
word, once at APB ACCESS completion. A WDATA read returns the newest successfully
enqueued word while nonempty, or zero while empty, without changing the FIFO.
Popping older words leaves this value unchanged until the FIFO becomes empty
or another successful enqueue updates it. Rejected writes and zero-strobe
writes do not change this readback. This is a view of the newest queued word,
not a sender-specific delivery acknowledgement.
RDATA writes do nothing. An empty RDATA read returns zero
without a pop; SR.COUNT distinguishes emptiness from a zero-valued message.

CR writes and SR.IF/SR.OVERRUN W1C honor PSTRB (low byte). WDATA writes require
PSTRB=1111; partial and zero-strobe WDATA writes are ignored without enqueuing or
setting OVERRUN. Reserved and direct unaligned APB accesses read zero/ignore
writes. The mailbox always asserts PREADY and never asserts PSLVERR. Effects
occur only at ACCESS completion; SETUP cannot enqueue, dequeue or acknowledge.
The AHB bridge can still reject invalid AHB transfers or forbidden routes.

A full-FIFO word write **discards the incoming word and sets SR.OVERRUN (bit 1)**.
It completes successfully without waiting or generating a bus fault. Existing
words, COUNT, pointers and WDATA readback are unchanged. Merely filling the FIFO
does not set OVERRUN. OVERRUN is sticky independently of IE and IF; draining does
not clear it. A low-byte W1C of bit 1 clears it even while full, and another
full-FIFO word write sets it again. Hardware set takes precedence over clear.
OVERRUN is a diagnostic flag and does not add another IRQ condition:
IRQ remains IE AND IF. Software can acknowledge IF and OVERRUN separately.

Do not wait for space by holding PREADY low: the receiver needs the same shared
APB bridge to drain RDATA, causing deadlock. A count read is not a reservation
for competing senders. Bounded outstanding work or software flow control is
needed for lossless delivery. A successful store does not prove enqueue; neither
OVERRUN nor WDATA readback identifies which producer lost a message.

Global reset empties FIFOs, clears IF, OVERRUN and IE, and resets watermarks to zero.
Initial per-worker reset holds do not reset the shared peripheral; queued words
and flags survive worker release. CPU identification and release stay in the
separate startup-control block.

## Software and validation

`sw/include/j2_mailbox.h` supplies base-parameterized word-access helpers.
`sw/include/j2_mailbox_regs.h` mirrors `MailboxRegisters`; a regression test checks
that the generated header matches. No fixed board address is compiled into the
helper. `mailbox_send` is a void store, not a multi-producer try-send guarantee.

Senders write `ipcBase + 0x10*destination + 0x8`. A receiver uses its own bank:
configure CR, inspect SR.COUNT, read RDATA, then acknowledge SR.IF after servicing.
Serialize local foreground/ISR consumers. Bound work per ISR invocation; if
COUNT stays above the watermark, the interrupt stays asserted for later service.
Shared-memory pointers require publication ordering before WDATA; validate SRAM
first and qualify the real MIG path before relying on DDR descriptors.

Validation covers:

1. All bank offsets, CR/SR read-only fields, reserved fields and PSTRB handling.
2. FIFO ordering/wraparound, full/empty, zero messages, WDATA newest-word readback,
   RDATA write-ignore and exactly-once enqueue/dequeue under contention and waits.
   Check WDATA after older words are popped, after drain-to-empty, after refill,
   and after rejected/zero-strobe writes; reads must not alter count or IF.
3. Strict threshold boundaries: COUNT equal to watermark must not set IF;
   COUNT one greater must set it, including watermark zero at empty/nonempty.
4. Sticky IF and OVERRUN, independent W1C, overflow preserving old data,
   W1C above/below threshold, masked arrival, enable-after-arrival,
   watermark changes and correct local IRQ routing through INTC.
5. Software bank selection and single-consumer discipline. Verify that the shared
   APB interface has no caller filter and that the driver uses word RDATA reads.
6. Multiple producers, overflow handling without APB deadlock, whole-system reset
   and messages retained while receiver interrupt delivery is disabled. Real worker
   reset/release validation awaits the quad SoC.

Tests and reproduction commands:

- `j2.periph.J2MailboxSpec`: register layout, strobe/no-fault behavior, sticky
  flags, overflow, threshold changes and randomized reference-model comparisons
  at depths 1, 3, 4 and 15 (including one and 32 banks).
- `j2.bus.J2MailboxFabricSpec`: eight synthetic I/D managers, real matrix/BIU,
  AHB-to-APB bridge, APB matrix, mailbox and four private INTCs. Exercises concurrent
  producers, exactly-once commits, no-fault overflow, LE byte lanes, instruction
  access rejection, lock isolation, IRQ routing and whole-system reset.
- `python3 -m unittest discover -s tools -p test_mailbox.py`: host test of software
  bank selection, register encodings and independent W1C stores, plus freestanding
  SH-2 compilation verifying word-sized send/receive accesses (when the local
  toolchain is installed).

Run the mailbox suites from the repository root:

```sh
cd spinal
../tools/local/bin/sbt 'testOnly j2.periph.J2MailboxSpec j2.bus.J2MailboxFabricSpec'
```

They also run in the normal `make spinal-test` regression. Use an RTL instance
name such as `ipc`; `mailbox` is a SystemVerilog keyword.

Validation on 2026-11-21 passed **55 Scala/Verilator tests** across the mailbox,
eight-port BIU, AHB/APB fabric and private INTC suites, plus **two software tests**
(including the installed SH-2 cross-compiler). The mailbox adds 12 RTL tests.
The combined simulation log is `build/mailbox-regression.log`; reproduce with:

```sh
cd spinal
../tools/local/bin/sbt 'testOnly j2.periph.J2MailboxSpec j2.bus.J2MailboxFabricSpec j2.bus.J2BiuQuadSpec j2.bus.Ahb5Spec j2.bus.J2ApbFabricSpec j2.bus.J2AhbBoundarySpec j2.bus.apb.Apb4Spec j2.core.intc.J2IntcSpec j2.core.intc.J2IntcPpbSpec'
```

These are simulation tests with synthetic bus managers, not four executing CPUs.
FPGA validation requires the quad target and is not claimed at this milestone.
