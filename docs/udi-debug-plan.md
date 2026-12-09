# J2 UDI execution based debug implementation plan

The ALIENTEK ATK-S6-PRO X16 (Xilinx Spartan-6) supports **Tunneled Transport
through USER4** using its FTDI programming cable. This repository supplies
the hardware, a stock OpenOCD raw-scan regression, and a board profile for
validating a tunnel-capable SuperH OpenOCD. Host driver development is separate.
[Build and hardware test commands](udi.md#udi-over-the-fpga-programming-cable).

JTAG Transport on the single-core Tang Primer is the tested baseline.
All ten monitor commands and all seven ASE instruction comparators have passed
on that board. Watchpoint stops, stepping and multicore debug remain planned.
See the [implemented UDI contract](udi.md) and [controller plan](ase-ubc-plan.md).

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
- This repository owns the RTL, board integration, raw JTAG test scripts and
  physical validation. The SuperH OpenOCD driver is developed separately.

## Core composition and private interfaces

The address refactor places shared IP at `0x40000000–0x4FFFFFFF` and core-private
PPB at `0xE0000000–0xEFFFFFFF`. Both ranges are non-cacheable for instruction and data accesses.
The entire PPB range is executable. CPU instruction and data ports feed the
private APB4 matrix through one private BIU and a shared bridge. Unassigned
addresses fault locally. Assigned register blocks remain small.
The implemented leaf map is listed in [the SoC reference](soc.md).

Use the existing `J2CoreConfig.udiEnabled` switch for the ATK debug image.
`exposeDebug` controls the separate observation interface. RAM and UBC banks
already exist in each core. Retain one owner for each architectural register
and extend the typed UBC service with precise execution-boundary services.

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
application's exception handlers. The raw hardware tests can check the returned
fault word and error latch. The host session owns reporting that fault through
debugger memory operations.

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

## SuperH OpenOCD integration

The SuperH driver supports Tunneled Transport through the per-target option
`-tunnel-ir`. The ATK-S6-PRO profile uses reset attach. Both byte orders
passed the native driver regression at 500 kHz and 1 MHz, and the GDB
breakpoint check at 1 MHz.
[Commands, coverage and detach behavior](udi.md#superh-openocd-and-gdb-on-atk-s6-pro).

- Select JTAG Transport or Tunneled Transport per `sh` target. Existing
  Renesas and ST profiles default to JTAG Transport. For Tunneled Transport
  on the XC6SLX16, bind the target to the physical FPGA TAP with
  `-chain-position xc6slx16.tap`. Both transports expose the same IR/DR
  scan operation with an explicit width and captured reply. Keep SDSR polling, SDDR exchange and
  monitor sequencing above that interface. USB cable selection stays in
  OpenOCD's adapter configuration.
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
- Use four independent targets in the eventual quad build and preserve peer
  sessions when changing the active core. Report unsupported operations and
  exhausted hardware resources.

## Xilinx USER4 tunnel

OpenOCD selects USER4 in the FPGA's physical IR and sends each H-UDI IR or DR
scan as one FPGA DR scan. Chain discovery sees the XC6SLX16. The same FTDI
cable programs the board and reaches the J2 debugger.

### Separating transport from UDI access

`J2CoreConfig.udiTransport` selects one transport per UDI-enabled core at
elaboration. JTAG Transport is the default. The ATK-S6-PRO `fpga-udi` build
selects Tunneled Transport. The ordinary board build leaves UDI disabled.
As with the RISC-V split between transport and debug module, the board supplies
the physical scan path and the core owns debug state. The J2 host uses H-UDI
SDIR, SDSR and SDDR with either transport. [Board wiring](../spinal/src/main/scala/j2/board/atk-s6-pro/J2AtkS6ProSoc.scala),
[debug plugin](../spinal/src/main/scala/j2/core/udi/J2DebugPlugin.scala) and
[RISC-V Debug Transport Module](https://docs.riscv.org/reference/debug/v1.0/dtm.html).

```text
JTAG Transport     → JTAG pins → TAP state machine             ─┐
                                                                ├→ H-UDI scan registers ↔ J2Udi → ASE RAM / CPU
Tunneled Transport → FPGA user scan register → frame sequencer ─┘
```

| Component | Responsibility and boundary |
|---|---|
| JTAG Transport | Synchronize `J2UdiPins`, track TAP state and latch TDO on the falling edge of TCK. |
| Tunneled Transport | The vendor wrapper handles the user scan primitive, outer select, TAP reset, clock crossing and TDO return. It supplies selected capture, shift and update events to the frame sequencer. |
| Frame sequencer within Tunneled Transport | Decode selector, length, payload and trailer. Emit one logical IR or DR capture during the header, one shift per payload bit and one update on a valid outer Update-DR. Hold the outgoing bit for the reply slot. |
| Shared H-UDI scan registers | `J2UdiTap` owns Capture-IR, SDIR and its shift register, IDCODE, BYPASS, DR bit count, captured readiness and SDSR/SDDR phase. Both transports drive this same logic. |
| UDI controller | Keep image validation, descriptor and RAM writes, mailbox ownership, BREAK/BOOT and CPU reset hold in `J2Udi`. The controller supplies live status and accepts committed commands and words. |

**Transport to scan registers.** Use SoC-clock strobes for `capture`, `shift`,
`update` and `tapReset`, with `IR/DR`, one TDI bit and one TDO bit. Capture
loads the selected shift register. Each shift returns its pre-shift low bit
and consumes TDI. JTAG Transport latches TDO on its falling edge. Tunneled Transport saves
the returned bit for the following outer slot. Pause emits no event. Reset has
priority and discards speculative shifts. Select the transport at elaboration
so the single-core LX16 instantiates one producer, one set of shift registers
and one UDI controller.

**Scan registers to controller.** Bundle the signals that already join
`J2UdiTap` and `J2Udi`. Toward the controller these are the selected 16-bit
`instruction`, a one-cycle `command` carrying a changed SDIR, a one-cycle
`received` carrying an accepted 32-bit word, and TAP reset. In the return
direction they are `status[31:0]`, `data[31:0]`, `transferReady` and
`loaderHeader`. Snapshot the ready and header flags at DR capture. A ready
SDSR poll arms the next data scan on update. Commit an SDDR word once, only
after exactly 32 shifts and captured readiness. Preserve the existing first
DR32 descriptor immediately after ASERAM WRITE. Loader/APB completion and
mailbox ownership stay with the controller. This also gives a future
non-JTAG transport a target-side interface without requiring knowledge of
the BSCAN framing.

### Board and cable

- Target the **XC6SLX16-2FTG256I** on the X16 core board with ISE 14.7.
  Instantiate `BSCAN_SPARTAN6` with `JTAG_CHAIN=4`. The FTG256 BSDL assigns
  USER4 **`0x1B`** in a **6-bit** IR. The physical IDCODE is **`0x04002093`**
  with the high version nibble masked. The four user registers share the
  dedicated JTAG pins. [Spartan-6 primitive guide](https://docs.amd.com/api/khub/documents/vQtlI_b91BnfgS4vomaVZg/content#page=50).
- Use an opt-in debug variant of the existing **32 MHz** single-core board.
  Keep the wrapper, sequencer and UDI outside local CPU reset. The ATK button
  and clock locks control SoC reset. DDR calibration gates access to the MCB
  port. [Board generator](../spinal/src/main/scala/j2/Generate_AtkS6Pro.scala),
  [SoC](../spinal/src/main/scala/j2/board/atk-s6-pro/J2AtkS6ProSoc.scala)
  and [board clock and reset](../spinal/src/main/scala/j2/board/atk-s6-pro/J2AtkS6Pro.scala).
- The tested FT232H enumerated as `0403:6014` with product string
  `FTDI JTAG Cable`. Set `OPENOCD_FTDI_DESCRIPTION` to that string when using
  the default profile. It uses D0–D3 for TCK/TDI/TDO/TMS and `reset_config none`.
  The profile also accepts `OPENOCD_INTERFACE` for a different adapter configuration.
  [Board programming profile](../fpga/atk-s6-pro/program.cfg).

### Spartan-6 fit

The fit study used ISE 14.7, the big-endian 32 MHz ATK board at `963a87d`, its boot ROM,
board constraints, DDR3/MCB, SPI/XIP cache, I²C and UART. The UDI runs included
the real CPU, private debug logic and a fit-study USER4 sequencer. Each used
the same XST speed settings and MAP/PAR flow.

| ATK memory backend | UDI + USER4 | Slice LUTs / 9,112 | Occupied slices / 2,278 | RAMB16 + RAMB8 | Post-route minimum period |
|---|---|---:|---:|---:|---|
| Original inferred | Off | 8,186 | 2,276 | 23 + 0 | 29.416 ns |
| Original inferred | On | 9,158 | MAP failed | 23 + 0 | — |
| Wukong `Artix7MemoryBackend` | On | 9,158 | MAP failed | 23 + 0 | — |
| `Spartan6MemoryBackend` | Off | 7,616 | 2,277 | 23 + 4 | 30.089 ns |
| `Spartan6MemoryBackend` | Pin-driving prototype | 8,852 | 2,276 | 23 + 4 | 30.735 ns |
| `Spartan6MemoryBackend` | Tunneled Transport (BE) | 8,707 | 2,272 | 23 + 4 | 29.245 ns (34.194 MHz) |
| `Spartan6MemoryBackend` | Tunneled Transport (LE) | 8,776 | 2,277 | 23 + 4 | 30.912 ns (32.350 MHz) |
| `Spartan6MemoryBackend` | Tunneled Transport with revised ASE entry and return (BE) | 8,527 | 2,278 | 23 + 4 | 29.949 ns (33.390 MHz) |
| `Spartan6MemoryBackend` | Tunneled Transport with revised ASE entry and return (LE) | 8,527 | 2,274 | 23 + 4 | 29.794 ns (33.564 MHz) |

The last two rows include the SH-2 MAC.W correction. Both routed UDI images
meet the board's 32 MHz constraint. [Core review](isa/sh2-core-review.md)

The unmodified Wukong memory backend was tested on this design. XST accepted
its `ram_style="block"` attribute, then implemented the four 1024 × 8 ASE
RAM banks in distributed RAM. Both the default and Wukong policies exceeded
the LX16 limit by 46 LUTs. The ATK generator now selects
`Spartan6MemoryBackend`, which instantiates four `RAMB8BWER` half blocks for
ASE and uses XST inference for the boot ROM, microcode and main SRAM.
[Memory backend contract](memory-inference.md) and
[Spartan-6 backend](../spinal/src/main/scala/j2/vendor/xilinx/Spartan6MemoryBackend.scala).

The revised BE bitstream uses one BSCAN. It leaves **585 LUT sites** free
across 2,278 occupied slices. The LE image has four empty slices.
ISE TRACE reported zero setup and hold errors at the 32 MHz board target.
With the 1 MHz TCK constraint, the longest BE request path took 8.451 ns and
the reply net to BSCAN TDO took 1.718 ns. Each has a 25 ns budget.
The routed reports are `build/atk-s6-pro/udi/ise/j2_atk_s6_pro_map.mrp` and
`build/atk-s6-pro/udi/ise/j2_atk_s6_pro.twr`. The earlier fit-study reports
are in `build/atk-s6-pro/udi-fit-study/final-family-tunnel/`.
[USER4 constraints](../fpga/atk-s6-pro/udi.ucf) and [hardware results](#xilinx-acceptance).

The Spartan-6 primitive simulation returned the FPGA ID `0x04002093`, inner
Capture-IR `0xEFFD` and J2 ID `0x04A3200F` at 1 MHz TCK. It also exercised
short instructions, BYPASS, mailbox exchange, malformed-frame recovery and
4,096 APB reads with byte-masked writes across all 1,024 ASE words.
The inferred-memory ATK board regression passed both the DDR3/I²C boot test
and the ISA payload booted from flash.

### Wire format

Use the selector and length convention of the SiFive nested-TAP format. The
following **J2-specific** framing also returns Capture-IR and defers the inner
update until the outer frame is complete. The RTL and raw Tcl scripts share
this wire format.
The OpenOCD command `riscv use_bscan_tunnel` belongs to the RISC-V target.
[OpenOCD tunnel formats](https://openocd.org/doc/html/Architecture-and-Core-Commands.html).

One frame has **N + 12** outer Shift-DR clocks. Bit positions start at zero in
wire order. Each field shifts least-significant bit first, including on a
big-endian J2. Only the N payload bits clock the inner shift register.

| Outer bit position | FTDI sends (TDI) | FTDI receives (TDO) |
|---|---|---|
| 0 | Scan selector, 0 for inner IR or 1 for inner DR | Ignore |
| 1 through 7 | Unsigned literal bit count N. Phase one supports IR 4, 8 or 16 and DR 1 through 32 | Ignore |
| 8 through N + 7 | N input bits, starting with inner bit 0 | Ignore at 8. Positions 9 through N + 7 carry the preceding inner bits |
| N + 8 | Zero to drain the reply | Final inner bit, N − 1 |
| N + 9 through N + 11 | Three zeros | Ignore |

The receiver extracts **N bits starting at outer bit 9**. For a 32-bit
operation, allocate enough space for the 33-bit payload/readback field,
or pack the whole 44-bit scan. These bring-up vectors specify the integer
whose bit 0 is sent first. Leading zero padding is part of the stated width.

| Operation | Outer DR width | TDI value | Expected inner result |
|---|---:|---:|---|
| IR16, select IDCODE | 28 | `0x0EFFD20` | Capture-IR = `0xEFFD` |
| DR32, read IDCODE | 44 | `0x41` | Default J2 ID = `0x04A3200F` |
| DR3, poll SDSR under a mailbox instruction | 15 | `0x07` | Bit 0 gives readiness |
| DR4, shift `0xB` after selecting inner BYPASS | 16 | `0x0B09` | `0x6` from the one-bit register |

With the UDI image loaded and the FPGA TAP declared, these raw OpenOCD
scans exercise the first two vectors.
Splitting at bit 9 puts the decoded reply in the middle result field.

```tcl
irscan xc6slx16.tap 0x1b
drscan xc6slx16.tap 9 0x120 16 0x77fe 3 0
drscan xc6slx16.tap 9 0x041 32 0 3 0
```

### Sequencing, reset and timing

The Spartan-6 wrapper tracks the physical TAP from TMS on the rising edge of
TCK. It decodes the state before that edge so the last bit shifted on the way
to Exit1-DR is included. USER4 selection qualifies capture, shift and update.
Outer TAP reset reaches the inner transport independently of USER4 selection.
[Spartan-6 wrapper](../spinal/src/main/scala/j2/vendor/xilinx/Spartan6UserScan.scala).

At Capture-DR the sequencer starts a frame. The last length bit captures the
inner register and snapshots readiness. Each payload bit shifts the inner
register once and holds the outgoing bit for the next outer slot. Pause-DR
preserves the bit position. Only a complete frame with a supported length
and four zero drain/trailer bits produces an inner update at Update-DR.
An early update, extra bit or bad trailer resets the inner TAP to IDCODE and
aborts a partial upload. A completed image, pending mailbox word and CPU
reset hold survive TAP reset. Selecting a different outer instruction between
frames preserves the inner instruction. [Frame sequencer](../spinal/src/main/scala/j2/core/udi/J2TunneledTransport.scala)
and [shared scan registers](../spinal/src/main/scala/j2/core/udi/J2UdiTap.scala).

The wrapper registers the event and TDI together in the TCK domain and toggles a
bit synchronized to the 32 MHz SoC clock. The sequencer must consume each
event and return TDO before the host samples it. At the qualified maximum of
1 MHz TCK, a nominal half-period spans 16 SoC clocks. The board constrains
the bundled data and return paths. [USER4 timing constraints](../fpga/atk-s6-pro/udi.ucf).

### Transport regression coverage

The stock OpenOCD scripts select USER4 and issue `irscan` and `drscan` on the
physical FPGA TAP. They check the wire vectors above, then upload the raw
monitor and call the shared ASE command tests through `ase_scan kind width value`.
JTAG Transport supplies a direct implementation of that callback. A separate
test exercises the SuperH driver's native register, memory and run-control
commands. [Raw board regression](../fpga/atk-s6-pro/udi-test.cfg),
[shared command tests](../sw/ase/monitor-test.tcl) and [hardware commands](udi.md#udi-over-the-fpga-programming-cable).

The pin-level simulation uploads and runs the monitor in both byte orders.
The event-level sequencer test checks captured readiness, repeated instruction
updates, malformed frames and exactly one commit per valid frame.
[JTAG regression](../spinal/src/test/scala/j2/core/udi/J2UdiSpec.scala) and
[sequencer regression](../spinal/src/test/scala/j2/core/udi/J2TunneledTransportSpec.scala).

### Xilinx acceptance

The ATK-S6-PRO X16 passed these checks on December 8–9, 2026 using one FT232H
for configuration and debug. The big- and little-endian production bitstreams
both met the 32 MHz board target. [Routed utilization and timing](#spartan-6-fit).

| Check | Observed result |
|---|---|
| USER4 at 500 kHz and 1 MHz | FPGA ID `0x44002093`, Capture-IR `0xEFFD`, J2 ID `0x04A3200F`. IR4/8/16, BYPASS, Pause-DR/resume and an unrelated outer instruction passed. |
| Upload and recovery | Truncated RESET NEGATE preserved CPU reset hold. A TAP reset aborted a partial upload. After a successful upload, a second TAP reset preserved the pending `0x42524B0C` boot marker. Three untouched ASE RAM words read zero after fresh BE configuration. |
| Raw monitor, BE and LE at both rates | Version `0x54471020`. BAR3 stopped at PC `0x400` with marker `0x42524B04`. Commands 0–9 passed, including register writes, byte lanes, instruction injection, fault recovery, GO and live BREAK. |
| Native SuperH driver, BE and LE at both rates | Byte and halfword writes produced `0x11A5B6C7` (BE) and `0xB6C7A544` (LE). Saved-register and block access, a hardware breakpoint at `0x402`, live halt, reset-halt and resume passed. |
| SH GDB 17.2, BE and LE at 1 MHz | Stopped at `0x404` with R0 = `0xF0`. After breakpoint removal, explicit resume and detach, a raw scan returned running status `0x01`. |
| Configuration flash | Both MCS images were programmed at `0x000000–0x07165B` on the W25Q128. For each write, a 16 MiB readback matched the MCS over its range and the backup everywhere else, including the BE application at `0x100000`. After the LE flash reload, OpenOCD read `f0 e0 0c 60` at `0x400` and hit the breakpoint at `0x402`. |

Paths below are relative to `build/` for BE and `build/little/` for LE.
The raw monitor images contained 1,208 bytes (BE) and 1,148 bytes (LE).
The packaged monitor adds an eight-byte header.

| Validated artifact | BE SHA-256 | LE SHA-256 |
|---|---|---|
| `atk-s6-pro/udi/ise/j2_atk_s6_pro.bit` | `17c717158bda2a111c2037310a4c6c5cbbc54422d19c1127b7ae5bd4e9a73b21` | `ee90e3bfa43315ff7b2abb42d7a98a1a8cc4e0c89b9e3de7fa67847147369b4a` |
| `atk-s6-pro/udi/flash/j2_atk_s6_pro.mcs` | `5a2aa66c47bd002bbba9949780ccaae668c43656a5870565854f7d180a1446e1` | `d5c1fcf65f91827dce7b67537c8549c2fad4de4f69235b9a7d8b80fcdb63d89b` |
| `ase/monitor.shbin` | `43ded34f24ed74594e30979e72fc4a9ef05db1b63143134b45224a2844aa05ab` | `7be8e166b40379905871c108ddcd1f1fbfc6094453f004abaec5af9eb153e7c2` |

## Later boards and multiple cores

| Follow-up | Fabric and host work after Xilinx acceptance |
|---|---|
| Wukong V1, Artix-7 | Reuse the sequencer with `BSCANE2(JTAG_CHAIN=4)` and outer USER4 `0x23` on the XC7A100T. The board generator runs at 72 MHz. |
| Gowin Tang Primer 25K | Wrap `GW_JTAG`. ER1/ER2 use candidate 8-bit instructions `0x42`/`0x43` on this part. Verify capture/shift timing and opcode on the GW5A-25B. For the standalone non-FTDI GWU2X (`33aa:0120`), Gowin MCU Designer ships an OpenOCD driver and openFPGALoader provides a libusb implementation. Identify the Dock's separate WINUSB interface from its own descriptors. |
| Anlogic original Tang Primer | Wrap `EG_PHY_CONFIG` using its two user scan enables and TDO inputs. Obtain the EG4 USER opcode mapping from an instruction table or ChipWatcher trace. openFPGALoader implements the original non-FTDI cable (`0547:1002`). Anlogic's Windows `al_link` driver defaults to a different USB ID (`336c:1001`). |

The Gowin and Anlogic wrapper probes were routed in vendor tools during research. Physical USER
scans and native adapter support in the checked SuperH OpenOCD build are
outstanding. Reuse the verified J2 framing behind each wrapper and qualify
the matching USB backend independently. [Vendor primitive and board evidence](udi.md#vendor-and-board-findings)
and [USB driver sources and cable identification](udi.md#usb-cable-support-in-openocd).

For Wukong quad, plan to select one of four private UDI TAPs behind USER4.
Latch the core selection between complete scans, route scan events only to
that core and return its TDO. A serial chain with three peers in BYPASS would
give the selected TAP 35 clocks for a DR32 transfer, which its exact-width
SDDR commit rejects. Define the core-select encoding in the quad extension
and keep the single-core vectors as regression tests. Associate each OpenOCD
target with its core index. Verify that selecting another core preserves a
pending SDSR/SDDR exchange, ASE state and CPU reset holds. Define and test
the scope of TAP recovery for each core before enabling multicore attach.

## Delivery order and acceptance

1. Complete: RAM, reusable ASE/application peripherals, PPB integration,
   diagnostic observations and directed tests, described in [the detailed plan](ase-ubc-plan.md).
2. Complete: optional TAP, loader and mailbox, including reset-held upload.
3. Complete: forced-break boundaries, entry/return, reset arbitration and the
   ten-command monitor with private fault recovery. Existing host drivers need
   J2-specific error-latch handling to surface target bus faults automatically.
4. The single-core ATK build implements Tunneled Transport with shared H-UDI
   scan registers. See the [hardware acceptance results](#xilinx-acceptance).
5. The SuperH driver and GDB passed the single-core Tunneled Transport tests on
   the ATK-S6-PRO. [Target profile and test commands](udi.md#superh-openocd-and-gdb-on-atk-s6-pro).
6. Extend UBC run control to watchpoints and stepping, then qualify independent
   quad debug. The Gowin and Anlogic ports still need physical user-scan and
   USB adapter checks.

Test transport resets/aborts, short/full scans, repeated instructions, ownership
handshakes, BYPASS isolation and randomized clock phase. Test exact context
preservation with memory waits, MUL/MAC, TAS, SLEEP, interrupts, faults and delay
slots. Exercise all monitor commands, bounds, memory-error recovery, reset
context and repeated sessions. Verify all UBC channels, stepping, watchpoints
and per-core isolation.

For the broader CPU and quad milestones, run Scala and native ISA/RTE/interrupt
regressions, quad boot/TAS/IPC tests and both CoreMark seed sets. Qualify existing board configurations and the
debug-enabled quad at 64 MHz, including timing, CDC and RAM inference. Hardware
qualification uses volatile FPGA programming and RAM-resident debug tests.

The longer-term multicore milestone includes four-core OpenOCD/GDB debugging,
preserved architectural state across debug transitions and passing
debug-disabled regressions.

## References

- [H-UDI scan and loader contract](udi.md#tap-and-loader)
- [Monitor protocol](udi.md#ase-monitor-commands)
- [Break controller register map](ubc.md)
- [Current CPU ownership and timing](cpu-architecture.md)
- [Current PPB and INTC](ppb-intc.md)
