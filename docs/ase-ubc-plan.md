# SH-2A ASE and application UBC implementation plan

Status: PPB RAM, both register banks, comparators and diagnostic CPU observation
are implemented. Optional UDI forced-break entry/return is implemented; precise
UBC request integration remains planned. See [UDI](udi.md). See the
[current register and RAM contract](ubc.md) and [UDI plan](udi-debug-plan.md).

## Register banks and ownership

Use separate SH-2A banks as selected after checking the XsSight `.cpu` and `.XSP`
files. This supersedes the provisional shared seven-channel design and its
first-five-channel software reservation. Do not reuse that proposal's bit layout.

- ASE bank: `0xE0000200`, two full channels, one step channel and seven simple
  instruction channels. PCB is at +0xC0, arm bits at +0xCC, match flags at +0xF0.
- Application bank: `0xE0000300`, two full channels with independent BRCR at +0xC0.
- ASE RAM: `0xE0010000–0xE0010FFF`, private executable storage per core.

Both banks use the reusable `J2Ubc` peripheral and are software-visible without
an access-mode filter. Their configuration and flags are independent. The exact
implemented masks and reserved fields are documented in [UBC](ubc.md); generated
software constants come from `J2UbcRegisters` and `J2Ppb`.

## PPB integration

The whole `0xE0000000–0xEFFFFFFF` PPB is executable and non-cacheable. Both CPU
ports reach the private APB4 matrix through one private BIU and a shared bridge.
ASE RAM and the two UBC banks are APB4 slaves. Registers support aligned words
and native application BBR halfwords. RAM supports BE32 byte, halfword and word
transfers. Unassigned addresses fault
locally without leaking requests or lock reservations onto the board fabric.

`J2UbcPlugin` supplies the two register ports and typed raw match notifications.
It observes instruction admission and successful operand transfers. The following
boundary rules describe remaining work before those notifications may stop the
core. They must not be replaced with a generic peripheral IRQ.

ASE events require monitor entry independent of SR.I, using the boundary hold/drain
controller already implemented for forced UDI entry. Precise UBC request
qualification remains to be connected. Application
channel events require the user-break exception path. Preserve interrupt pending
state while implementing these distinct consumers. Local core reset clears both
banks; RAM contents survive reset. UDI owns image validity and upload access while
the CPU is held in reset.

## Match engine behavior

Retain UBC comparison semantics: instruction/data cycle selection, read/write,
operand size, masked address, optional masked data, and before/after instruction
execution. Implement only documented capabilities of each supported channel.
Do not treat unsupported cycle selections as match-any conditions.

For address masks, a one ignores the corresponding bit. Instruction comparison
uses the logical instruction PC, including the retained lower halfword of an
aligned fetch. Do not compare only the aligned AHB fetch address. An unmasked
odd BAR must never match an instruction address.

For data transfers, ignore address bits below the actual transfer width as well
as BAMR-selected bits:

```
((accessAddress ^ BAR) & ~(BAMR | lowMask)) == 0
lowMask = 0 for byte, 1 for halfword, 3 for longword
```

Thus BAR `0x1003` can match a byte at `0x1003`, a halfword at `0x1002`, or a
longword at `0x1000`, when size selection permits it.

Extract the addressed BE32 read lane before comparison; replicate a byte across
four bytes and a halfword across both halfwords. Writes use the actual truncated
source value, replicated in the same way. Compare this value against BDR with
BDMR one-bits ignored. Do not compare sign-extended load results or unrelated
bus lanes. Data comparison requires an explicit operand size.

Observe successful CPU accesses before private/external routing, so PPB and
cached accesses are included. A waited transfer creates one completion event.
Misalignment faults, AHB ERROR responses, abandoned prefetches and system-entry
microsteps must not produce successful access matches. Peer-core and DMA
traffic are outside the first implementation.

Keep diagnostic match flags separate from eligible requests. Disarmed channels
may record matches as in the recovered behavior,
but stale flags must not fabricate a new request when a channel is later armed.
Define flag clear semantics from the implemented map and test simultaneous
hardware-set/software-clear behavior explicitly. Neither software owner may
clear the other owner's flags during ordinary cleanup.

## Precise execution boundaries

Add a typed execution-boundary service; the existing `retired` observation is
not a precise commit indication. Publish:

- A stable, qualified instruction offer before its first architectural effect,
  plus a once-only issue pulse and instruction identity.
- Once-only successful data completion with instruction identity, PC, address,
  direction, size and comparison data.
- Instruction/group completion with the resolved resume PC and committed state.
- Explicit fault/flush cancellation and reset/mode qualification.
- A stable ready/valid break request carrying channel mask, owner, kind, matched
  PC, data-access details and resume PC.

A delayed branch and its required delay slot form one group. A pre-execution
break normally prevents the matched instruction from issuing; a slot match is
retained through the slot and taken before the destination instruction. A
post-execution instruction match, including single-step, waits for the group to
complete. Keep the matched PC separate from the resulting resume PC.

Drain deferred register-file Z writes, load/SR writeback, multiplier completion,
active data/fetch transactions and TAS locks. Blocking instruction admission
must still allow older slots to advance with no-effect bubbles. Freezing all
pipeline movement before those writes commit is incorrect.

For the initial precise-watchpoint implementation, serialize application
instruction groups while an armed channel can request a data break. A read-data
condition is unknown until completion; reacting only after the match could allow
younger instructions to modify state. Allow the required delay slot and all
microcode continuations. Do not add serialization when these channels are unarmed.
A later optimization can restrict the interlock to potentially matching accesses.

Data breaks are post-execution. TAS can match its read/write, but must finish the
locked operation before entry. Multi-access instructions accumulate channel hits
and retain the first matching access. A later synchronous fault in that group
wins; do not replay stores or roll back completed external side effects.

At a safe boundary, latch a request and hold its payload until the relevant
entry consumer acknowledges it. Preserve all matching channel bits and use
oldest program order for the primary cause. Define simultaneous application/ASE
request priority when their consumers are implemented. Reset supersedes both.

ASE comparison and stepping must not retrigger inside monitor execution. Retain
asynchronous interrupt pending state while the monitor runs. Single-step defers
asynchronous interrupt acceptance for one instruction/group; synchronous faults
still take effect. Step-on-SLEEP must finish the step rather than wait forever
for an unrelated wake source.

## Firmware and host contract

ASE host allocation uses its two full channels for address/data conditions, its
step channel for masked-PC after-execution conditions, and seven simple channels
for exact instruction addresses. Report capacity from these capabilities. Do not
borrow application channels. Debugger cleanup leaves the application bank alone.

Park unused ASE comparators at odd addresses, disarm before reconfiguration,
clear only intended W0C flags and preserve PCB bits in shared control/status
words. The application bank has its own two-channel initialization and cleanup.
Regenerate `sw/include/j2_ubc_regs.h` from the RTL definitions after map changes.

## Remaining implementation sequence

1. Add precise instruction/group completion and admission interlocks, retaining
   diagnostic comparison events as distinct from eligible stop requests.
2. Test stable requests with explicit entry consumers, including fault and flush
   cancellation, delayed branches, TAS and deferred writes.
3. Implement monitor entry/return and application user-break exception delivery.
4. Connect UDI loading and monitor mode, suppress recursive ASE comparison, then
   finish host allocation, stepping and multicore validation.

Required boundary tests cover no younger side effects before a stop, all older
writes committed, read-data watchpoint serialization, masked and simultaneous
interrupts, SLEEP, MUL/MAC, delay slots, multi-access faults and reset arbitration.

The peripheral increment tests register masks/strobes/W0C races, all channel
classes, operand sizes and values, independent banks/cores, reset behavior, RAM
lanes and decode, actual RAM execution and live CPU match flags. Core-boundary
work also requires native ISA/RTE/interrupt and quad regressions. End-to-end claims
require real monitor/host tests and board timing qualification.

## References

- [7206 XsSight CPU profile](../../J2_Ref/SuperH_DebugSpec/SW/XsSight/CPU/7206.cpu)
- [7206 XsSight peripheral map](../../J2_Ref/SuperH_DebugSpec/SW/XsSight/CPU/7206.XSP)
- [Recovered break controller](../../J2_Ref/SuperH_DebugSpec/OUT/BREAK_CONTROLLER.md)
- [SH7206 manual extraction, chapter 6](../../J2_Ref/SuperH_DebugSpec/OUT/text/REN_r01uh0283ej_sh7206_MAH_20110822_1.txt)
