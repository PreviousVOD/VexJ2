# J2 UDI execution based debug implementation plan

Status: planned, not implemented. The first implementation increment is the
[core-private ASE UBC](ase-ubc-plan.md). Each CPU executes a source-built SH-2
monitor from private ASE RAM; UDI transports the monitor and its mailbox words.

## Agreed scope

- Use a J2-specific hardware profile with the recovered H-UDI transport and
  ten-command monitor protocol. Unmodified proprietary monitor binaries are not
  an acceptance requirement.
- Support live attach, reset-and-boot attach, halt/resume, registers, memory,
  single-step, hardware instruction breakpoints and data watchpoints.
- Integrate four independent Wukong cores, each with private ASE RAM, debug
  state, UBC and UDI TAP. Do not implicitly halt or reset peer cores.
- Implement one UBC/break controller per core, with one shared register block on
  PPB. Channels 0–4 are reserved for the ASE monitor by software convention;
  application software uses the trailing channels and preserves the ASE fields
  when writing BRCR or other shared registers. There is no separate application
  bank, alias, access-controlled view or hardware write mask hiding ASE channels.
  This supersedes the earlier separate-bank and ten-slot allocation proposals.
- Use documented J2 behavior where the recovered register descriptions are
  incomplete. Finalize the shared channel/register map before UBC implementation;
  do not assume the earlier SH-2A ASE-only masks describe this combined controller.
- Board reset always wins. A reset-held worker can receive an ASE image but
  cannot execute its monitor until the board's core-control hold is released.
- Extend the canonical OpenOCD `sh` implementation in the sibling debug research
  repository. Preserve existing Renesas and ST target profiles.

## Core composition and private interfaces

The address refactor places shared IP at `0x40000000–0x4FFFFFFF` and core-private
PPB at `0xE0000000–0xEFFFFFFF`. Both ranges are non-cacheable for instruction and data accesses.
The entire PPB range is executable. Instruction and data ports share the private
fabric; unassigned addresses still fault locally. Assigned register blocks remain small.
The implemented leaf map is listed in [the SoC reference](soc.md).

Add optional `J2DebugConfig` independently of the existing `exposeDebug`
observation option. Keep debug disabled in existing core/board configurations
and enable it in Wukong quad. Introduce typed debug, UBC and execution-boundary
services; retain one owner for each architectural register.

| Per-core region | Planned use |
|---|---|
| Within PPB, base to be assigned with RAM integration | 4 KiB executable ASE RAM |
| `0xE0000100–0xE00001FF` | Debug control, saved PC/SR/SP, mailbox, cause and fault status |
| `0xE0000200–0xE00002FF` | Shared UBC registers for ASE and application channels |

ASE RAM uses synchronous inferred block RAM. Reserve the first 3 KiB for monitor
code/data, 512 bytes for injected instructions and 512 bytes for context/stack;
enforce section sizes at link time. Place ASE RAM inside PPB and route both I/D
accesses through the existing private fabric. The entire PPB range is executable,
including mapped registers; do not add an aperture-wide or ASE-only execution
restriction. Current APB register leaves require aligned 32-bit accesses. Define
RAM byte/halfword/word lane behavior separately when the RAM leaf is integrated.
The earlier `0xFC000000` RAM proposal is withdrawn; no RAM leaf is added by the
bus-address refactor.

Keep UDI transport, image-valid state and ASE RAM outside local CPU reset. Local
reset retains the image; system reset invalidates it. UBC reset behavior is
specified in the detailed controller plan.

## UDI transport and monitor

Implement a reusable 16-bit emulation TAP with constant Capture-IR, LSB-first
shifting, one-bit BYPASS and SDSR/SDDR ownership handshaking. Support ASERAM WRITE
(`5`), RESET NEGATE (`6`), RESET ASSERT (`7`), BOOT (`8`) and BREAK (`C`). Decode
the upper nibble for short/full-width scans; command side effects require a
change in latched SDIR. Reserved commands have no execution side effects.

Use loader packer 1: start offset in the high halfword and inclusive final-word
offset in the low halfword. Check alignment/bounds, acknowledge committed RAM
writes and mark the image valid only on complete upload. Upload is allowed while
application code runs or the core is held in reset, but not while ASE executes.

Add a J2 status instruction (`2`, fixed 32-bit DR) reporting image validity,
reset hold, debug state and transport/monitor errors without consuming mailbox
data. TAP reset clears scan state without resetting the CPU or discarding a
completed monitor mailbox word. BYPASS preserves each core's session.

Build repository-owned SH-2 assembly under `sw/ase`, with a linker script and
big-endian monitor container. Implement commands 0–9, the existing 23-word
context-frame ordering, BRK notifications, subword conventions and instruction
injection. Return protocol version `0x54471020`; advertise J2 capabilities
separately. Validate indexes, ranges and injection lengths, including appended
RTS/NOP space.

Monitor memory faults use a private recovery path, preserve the application
context, report failure and resynchronize the mailbox; they must not enter the
application's exception handlers. Implement and verify this recovery contract
jointly with the host driver before enabling debugger memory operations.

## Execution control

Introduce a precise instruction-boundary handshake. The existing `retired`
signal is an observation signal and cannot serve as a commit interface. Stop new
instruction selection, finish the active instruction and required delay slot,
then drain outstanding memory, TAS locks, multiplier results and deferred
register writes. A UBC pre-execution match must stop selection of the matched
instruction before its first effect.

Save resume PC/SR/R15 privately, switch to the ASE stack/entry and let the monitor
save the remaining state. Do not write the application stack or change VBR.
Use `0x004B` as a non-delayed ASE-only return instruction; after draining monitor
effects, restore PC/SR/SP atomically. It remains illegal in application mode and
when debugging is disabled. Flush fetch state on entry/return.

Retain interrupt pending state while suppressing interrupt acceptance and UBC
comparison in ASE mode. Older synchronous faults precede debug entry; pending
debug entry precedes asynchronous interrupt acceptance at a safe boundary.
BREAK wakes SLEEP. Step uses the UBC step channel and covers a delayed branch
plus its slot; asynchronous interrupt acceptance is deferred for that step.
The detailed UBC plan defines match qualification, status and precise boundaries.

UDI reset affects only the selected core and uses the existing safe reset
sequencer. RESET NEGATE never overrides board reset. Debug entry cannot bypass
an indefinitely stalled bus or a fatal exception-entry halt; report pending/fault
state rather than claiming a successful halt.

Keep strict SH-2 application decoding, including illegal `0x003B`. Software
breakpoint opcode support is deferred.

## OpenOCD integration

The inspected canonical baseline is `63d510808` in
`../J2_Ref/SuperH_DebugSpec/SW/openocd`. At implementation time, check its current
revision and changes before branching. Use an agent development branch/worktree
under the research repository's `OUT` directory; do not modify its human `sh`
branch. Build products and research outputs also belong under `OUT`.

- Add the J2 profile and relocated UBC configuration using the existing SH
  register model. Allocate debugger breakpoints/watchpoints/step only from ASE
  channels 0–4; preserve every trailing application channel and its control bits.
- Live attach uploads if needed, issues BREAK and reads the saved context.
  Never replace live PC/SP with reset vectors. Reattach to an existing monitor
  without replacing its saved context.
- Reset attach holds the selected core, uploads, issues BOOT and releases UDI
  reset. Initialize application context from that core's configured reset-vector
  table without executing application instructions. Report board-held workers.
- Implement watchpoint allocation/removal and breakpoint step-over. Do not rely
  on the existing successful-return watchpoint stub.
- Use four independent targets and preserve peer sessions when changing the
  active TAP. Report unsupported operations and exhausted hardware resources.

## Wukong quad connection

Chain TDI → CPU0 → CPU1 → CPU2 → CPU3 → TDO, with shared TCK/TMS/TRST. Reserve
these existing J10 pads and disconnect their GPIO outputs and interrupt inputs;
their software GPIO reads return zero. Retain other GPIO numbering.

| UDI signal | FPGA pin | Former software GPIO |
|---|---|---:|
| TCK | D5 | 24 |
| TMS | E5 | 25 |
| TDI | G5 | 26 |
| TDO | E6 | 27 |
| TRST# | G7 | 28 |

Sample external JTAG inputs in the system-clock domain with shared edge
detection. Require TCK high and low periods of at least eight system clocks;
default OpenOCD to 1 MHz. Add synchronization, constraints and wiring guidance.
FPGA configuration JTAG remains separate. Tang Primer and single-core Wukong
debug remain disabled in this release.

## Delivery order and acceptance

1. Finalize the combined UBC register map, then implement the reusable peripheral,
   PPB integration and its directed tests
   according to [the detailed plan](ase-ubc-plan.md). Keep the ASE entry consumer
   an explicit dependency rather than substituting a generic interrupt.
2. Implement TAP, loader, mailbox and ASE RAM.
3. Add precise execution boundaries, entry/return, reset arbitration and monitor.
4. Connect UBC events, finish host run control and qualify the quad board.

Test transport resets/aborts, short/full scans, repeated instructions, ownership
handshakes, BYPASS isolation and randomized clock phase. Test exact context
preservation with memory waits, MUL/MAC, TAS, SLEEP, interrupts, faults and delay
slots. Exercise all monitor commands, bounds, memory-error recovery, reset
context and repeated sessions. Verify all UBC channels, stepping, watchpoints
and per-core isolation.

Run the real OpenOCD driver against remote-bitbang RTL simulation before board
validation. Run Scala and native ISA/RTE/interrupt regressions, quad boot/TAS/IPC
tests and both CoreMark seed sets. Qualify existing board configurations and the
debug-enabled quad at 64 MHz, including timing, CDC and RAM inference. Hardware
qualification uses volatile FPGA programming and RAM-resident debug tests.

Completion requires four-core OpenOCD/GDB debugging, preserved architectural
state across debug transitions and passing debug-disabled regressions.

## References

- [Recovered H-UDI interface](../../J2_Ref/SuperH_DebugSpec/OUT/HUDI_INTERFACE.md)
- [Monitor loading](../../J2_Ref/SuperH_DebugSpec/OUT/MONITOR_LOAD.md)
- [Monitor protocol](../../J2_Ref/SuperH_DebugSpec/OUT/MONITOR_PROTOCOL.md)
- [Break controller reference](../../J2_Ref/SuperH_DebugSpec/OUT/BREAK_CONTROLLER.md)
- [Current CPU ownership and timing](cpu-architecture.md)
- [Current PPB and INTC](ppb-intc.md)
