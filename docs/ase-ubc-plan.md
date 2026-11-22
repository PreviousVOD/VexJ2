# Shared UBC and ASE break controller implementation plan

Status: planned, not implemented. This is part of the
[UDI execution based debug plan](udi-debug-plan.md). The bus-address refactor
reserves **`0xE0000200`** within the private PPB for one controller register
block; this address is not decoded as a peripheral until UBC is implemented.

## Controller ownership

Each core has one break controller and one set of registers, including BRCR.
The first five channels, numbered 0–4, are reserved for the ASE monitor.
Application software uses the trailing channels. This is a software allocation
convention: application code and monitor code access the same registers, without
separate banks, aliases, register views or hardware write masks hiding ASE bits.

Application read-modify-write operations must preserve the ASE-owned channel
fields. Monitor operations must preserve the application-owned channel fields.
The same rule applies to enable bits, before/after controls and match status:
clearing all flags or overwriting the whole BRCR is not valid session cleanup.

This supersedes the earlier proposal for two independent banks and its assumed
SH-2A ten-slot allocation. The earlier exact BAR/BBR/BRCR/CCMFR tables and derived
capacity claims are withdrawn; they described the recovered ASE-only layout,
not the combined controller specified here. There is no additional application
UBC reservation at `0xE0000300`.

The exact trailing-channel count, channel capabilities and combined BRCR bit
layout must be fixed before controller RTL or its software header is written.
The present instruction establishes ownership of channels 0–4, not a new total
channel count or a bit-for-bit mapping from the recovered ASE-only registers.
Keep the controller base separate from its relative register definitions so the
bus refactor does not embed an unconfirmed register layout.

## PPB integration

The private PPB aperture is **`0xE0000000–0xEFFFFFFF`**. Each core decodes it
locally for both instruction and data accesses. The whole PPB range is executable;
there is no execute-permission filter. Unassigned addresses fault without reaching
the shared fabric. Existing peripherals require aligned 32-bit accesses.
External shared IP occupies **`0x40000000–0x4FFFFFFF`**. Both regions are
non-cacheable for instruction and data accesses.

- Add the future UBC leaf at `0xE0000200` to the private APB matrix. Reserve
  `0x100` bytes for the leaf, subject to checking that the finalized combined
  register layout fits; leave the unused neighboring space unmapped.
- Implement a reusable `J2Ubc` component and a `J2UbcPlugin` service provider.
  The peripheral owns comparator configuration, status and pending match state;
  the scheduler and architectural plugins own execution and state changes.
- Expose a relative-address APB port and typed instruction/data/break ports.
  The PPB plugin subtracts the base before narrowing the leaf address.
- Validate one provider when configured. The later debug subsystem uses this
  same controller, rather than creating a second copy for ASE.
- Keep APB writes single-shot on transfer completion, honor PSTRB, preserve
  unaffected byte lanes and give reserved fields explicitly documented behavior.
- Local core reset clears that core's controller configuration and pending
  events. Reset, status, register writes and matching must remain isolated
  between cores, despite their identical PPB addresses.

Application-channel events and ASE-channel events have distinct consumers.
ASE channels request dedicated monitor entry, independent of SR.I. Application
channels use the eventual user-break exception path. They must not be silently
redirected to the monitor or exposed as ordinary peripheral IRQs. Define that
exception path with the combined register map before enabling application breaks.

## Match engine behavior

Retain UBC comparison semantics: instruction/data cycle selection, read/write,
operand size, masked address, optional masked data, and before/after instruction
execution. Implement only documented capabilities of each finalized channel.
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
may record matches if the finalized UBC contract follows the recovered behavior,
but stale flags must not fabricate a new request when a channel is later armed.
Define flag clear semantics from the finalized map and test simultaneous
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

Generate register constants and owner masks from one canonical layout. Provide
application helpers which preserve channels 0–4 in shared registers and monitor
helpers which preserve trailing application channels. These helpers express the
software convention; they do not imply hardware access restrictions.

Configure a channel while disarmed, then arm it last. Clean up only the owner's
channels and flags. For instruction breakpoints, preserve any user-channel state
while stepping over a debugger breakpoint. Single-step uses one of the five ASE
channels configured for an after-execution instruction match; it is not a
separate instruction or a second break controller.

Do not carry forward the previous seven-debugger-breakpoint capacity claim.
Debugger instruction breakpoints, data watchpoints and step share the first five
channels according to their finalized capabilities. OpenOCD must report actual
remaining capacity and reject unsupported conditions before changing registers.

The monitor programs UBC through ordinary memory commands and reports the
acknowledged cause snapshot. It must not infer a forced UDI break's cause from
unrelated sticky flags on application channels. The host's J2 profile uses the
relocated base without changing defaults for Renesas targets.

## Implementation and validation sequence

1. Finalize the combined channel/register table, owner masks, status-clear rules
   and application-event semantics. Retain the first-five-channel convention.
2. Implement the reusable APB peripheral and tests using synthetic typed events.
   Connect the optional PPB leaf and verify access/reset/isolation.
3. Add core instruction/data observation, precise completion and admission
   interlocks. Test with explicit entry consumers; do not use a generic debug
   interrupt as a stand-in for precise ASE entry.
4. Connect monitor entry/return and the application user-break path, then add
   host allocation, step-over and multicore validation.

Required tests cover:

- All register offsets, reserved bits, partial strobes, reset, held accesses,
  flag-clear races and shared-register read-modify-write preservation.
- Application code updating trailing channels without altering any ASE field;
  monitor initialization/removal/stepping without altering application channels.
- Instruction halfword-buffer hits, squashed fetches, retry deduplication,
  before/after matches, delay slots and odd-address parking.
- All data sizes and BE32 lanes, mask/value comparisons, overlap examples,
  wait states, faults, multi-access instructions and TAS.
- Stable requests under backpressure, correct owner routing and no duplicate
  event from retained pipeline state.
- Architectural witnesses proving no younger store escapes a precise stop and
  all older register/multiplier effects are committed.
- SLEEP, pending interrupts, synchronous exceptions and monitor exclusion.
- Full PPB aperture isolation, legacy-address non-aliasing and independent
  per-core state/reset.

The peripheral-only increment needs UBC/PPB/plugin tests and the Scala suite.
Core-boundary work also requires native ISA/RTE/interrupt and quad regressions.
End-to-end claims require actual monitor/host tests and board timing qualification.

## References and limits

The [recovered break-controller reference](../../J2_Ref/SuperH_DebugSpec/OUT/BREAK_CONTROLLER.md)
and [SH7206 manual extraction, chapter 6](../../J2_Ref/SuperH_DebugSpec/OUT/text/REN_r01uh0283ej_sh7206_MAH_20110822_1.txt)
provide comparison rules and examples of channelized register layouts. Their
ASE-only tables do not override the specified shared-register/channel ownership
model. Undocumented fields require evidence or an explicit documented J2 subset;
do not assign speculative hardware meanings to reserved BRCR fields.

Current implementation contracts are in [CPU architecture](cpu-architecture.md),
[PPB and INTC](ppb-intc.md) and [the SoC address map](soc.md).
