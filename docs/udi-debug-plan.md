# J2 UDI execution based debug implementation plan

Status: private ASE RAM, separate UBC banks, the optional emulation TAP, loader,
mailbox and forced-break entry/return are implemented. Single-core Tang is the
first UDI board target. All ten monitor commands passed in simulation and on the
physical FT232H probe. See [the implemented UDI
contract](udi.md) and [the controller plan](ase-ubc-plan.md). OpenOCD hardware instruction breakpoints use the ASE bank. Watchpoint stops, stepping and multicore connection remain planned.

## Agreed scope

- Use a J2-specific hardware profile with the recovered H-UDI transport and
  ten-command monitor protocol. Unmodified proprietary monitor binaries are not
  an acceptance requirement.
- Support live attach, reset-and-boot attach, halt/resume, registers, memory,
  single-step, hardware instruction breakpoints and data watchpoints.
- Integrate four independent Wukong cores, each with private ASE RAM, debug
  state, UBC and UDI TAP. Do not implicitly halt or reset peer cores.
- Use separate SH-2A ASE and application UBC banks, as confirmed from the XsSight
  CPU/peripheral files. ASE has two full channels, one step channel and seven
  simple PC channels; application UBC has two full channels and its own BRCR.
  This supersedes the provisional shared seven-channel design.
- Implement documented J2 subsets at the recovered offsets. Unsupported fields
  remain reserved; do not assign speculative meanings to undocumented ASE flags.
- Board reset always wins. A reset-held worker can receive an ASE image but
  cannot execute its monitor until the board's core-control hold is released.
- Extend the canonical OpenOCD `sh` implementation in the sibling debug research
  repository. Preserve existing Renesas and ST target profiles.

## Core composition and private interfaces

The address refactor places shared IP at `0x40000000–0x4FFFFFFF` and core-private
PPB at `0xE0000000–0xEFFFFFFF`. Both ranges are non-cacheable for instruction and data accesses.
The entire PPB range is executable. CPU instruction and data ports feed the
private APB4 matrix through one private BIU and a shared bridge. Unassigned
addresses fault locally. Assigned register blocks remain small.
The implemented leaf map is listed in [the SoC reference](soc.md).

Add optional `J2DebugConfig` for transport and execution control independently
of the existing `exposeDebug` observation option. RAM and UBC banks already exist
in each core. Enable UDI in single-core Tang first; extend it to Wukong quad afterward. Retain one
owner for each architectural register and extend the typed UBC service with
precise execution-boundary services.

| Per-core region | Planned use |
|---|---|
| `0xE0010000–0xE0010FFF` | Implemented 4 KiB executable ASE RAM |
| `0xE0000100–0xE00001FF` | Debug control, saved PC/SR/SP, mailbox, cause and fault status |
| `0xE0000200–0xE00002FF` | Implemented ASE break-controller bank |
| `0xE0000300–0xE00003FF` | Implemented application UBC bank |

ASE RAM uses synchronous inferred block RAM. Reserve the first 3 KiB for monitor
code/data, 512 bytes for injected instructions and 512 bytes for context/stack;
enforce section sizes at link time. ASE RAM is an APB4 slave. The UDI loader and
context sequencer reach it through a RAM-local port. The entire PPB range is executable,
including mapped registers; do not add an aperture-wide or ASE-only execution
restriction. APB registers use aligned words, with native application BBR
halfwords also supported. RAM supports naturally aligned BE32 byte/halfword/word
transfers. The earlier `0xFC000000` RAM proposal is withdrawn.

Keep UDI transport and image-valid state outside local CPU reset. RAM contents
already survive reset; add system-reset invalidation of the image-valid metadata
when transport is implemented. UBC reset behavior is specified in the detailed
controller plan.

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

Forced entry uses a precise instruction-boundary hold. Stop new instruction
selection outside delay slots, freeze the microsequencer, and drain older EX/MA/WB
operations and deferred register writes with pipeline bubbles. Wait for memory,
TAS reservations and the multiplier to finish before saving context. Older
synchronous faults take priority and release hold for normal exception handling.

Save resume PC/SR/R15 privately and R0 at ASE RAM +0x40. Read the handler and stack
pointers from RAM +0/+4, validate them, then exchange context through the register
owners and refill both instruction-fetch stages. The monitor saves the remaining
state on the ASE stack and temporarily installs private vectors for monitor faults.
The selected SH-2A PC transfers (`0x0n9B` and `0x0n8B`) access the saved PC.
The monitor saves and restores the application SR with ordinary SH-2 instructions.
The non-delayed ASE-only
instruction `0x004B` uses the reverse hold/drain/context-swap sequence and is illegal
in a branch delay slot. `aseMode` tracks monitor execution. See the
[implemented hold and entry contract](udi.md).

ASE before-execution PC matches enter through the handler pointer at RAM +0x24.
The existing `retired` signal is an observation signal and cannot serve as a commit
interface. A UBC pre-execution match must stop selection of the matched instruction
before its first effect; post-access and step requests must preserve their precise
resume boundary and cause until entry acceptance.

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
  register model. Allocate debugger breakpoints/watchpoints/step only from the separate ASE
  bank; preserve the independent two-channel application bank.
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
FPGA configuration JTAG remains separate. Tang Primer uses the separate single-core wiring described in [UDI](udi.md).
Single-core and quad Wukong UDI wiring remain planned.

## Delivery order and acceptance

1. Complete: RAM, reusable ASE/application peripherals, PPB integration,
   diagnostic observations and directed tests, described in [the detailed plan](ase-ubc-plan.md).
2. Complete: optional TAP, loader and mailbox, including reset-held upload.
3. Complete: forced-break boundaries, entry/return, reset arbitration and the
   ten-command monitor with private fault recovery. Existing host drivers need
   J2-specific error-latch handling to surface target bus faults automatically.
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
