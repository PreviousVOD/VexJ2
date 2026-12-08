# J2 UDI TAP and ASE entry

The optional `J2CoreConfig(udiEnabled = true)` adds a 16-bit H-UDI emulation
TAP, a monitor loader, a software mailbox and precise forced-break and hardware-breakpoint entry/return.
It is independent of `exposeDebug`, which only exposes observation signals.
On the single-core Tang Primer, physical FT232H tests cover monitor upload,
all ten ASE commands, fault recovery, live BREAK and instruction breakpoints.

## Tang build and wiring

Build the UDI board with `make BOARD=tang-primer-udi fpga`. Set `TD_HOME` to the
installed Tang Dynasty directory. The board's Anlogic project routes the five UDI
ports alongside the ordinary Tang I/O. Its bitstream and routed pin report are
`build/tang-primer-udi/anlogic/j2_tang_primer_udi.bit` and
`build/tang-primer-udi/reports/j2_tang_primer_udi_area.txt`.

Run `make BOARD=tang-primer-udi board-sim` to read IDCODE, shift data through
BYPASS and assert nTRST at the board's top-level pins. `make udi-sim` exercises
JTAG upload, debug entry and resume on the CPU. Use `make ase-monitor` to build
the monitor for OpenOCD and `make BOARD=tang-primer-udi fpga-program` to load
the bitstream into FPGA SRAM.

Wire the FT232H MPSSE low byte (ADBUS) to the Tang Primer side headers.
When several FTDI cables are connected, select the Tang probe explicitly.
The tested Adafruit FT232H uses `adapter usb vid_pid 0x0403 0x6014`,
`adapter serial 0ABCDEF`, and `ftdi channel 0` in OpenOCD.
The header pin numbers and FPGA balls are on sheet 2 of the
[board schematic](LicheeTang+RV.pdf).

From the J2 repository root, start the SuperH_DebugSpec OpenOCD build with the
Tang UDI configuration:

```sh
../J2_Ref/SuperH_DebugSpec/SW/openocd/build/src/openocd -f fpga/tang-primer-udi/udi-openocd.cfg
```

| FT232H | UDI signal | Tang net | Header pin | FPGA ball | Direction |
|---|---|---|---|---|---|
| D0 | TCK | T3_P | J3 pin 6 | N5 | FT232H → Tang |
| D1 | TDI | T3_N | J3 pin 8 | P5 | FT232H → Tang |
| D2 | TDO | T11_N | J3 pin 10 | T7 | Tang → FT232H |
| D3 | TMS | T11_P | J3 pin 12 | R7 | FT232H → Tang |
| D4 | nTRST | B13_N | J2 pin 26 | C15 | FT232H → Tang |
| GND | Ground | GND | J3 pin 14 | — | Common ground |

Use 3.3 V signaling and drive D4 high during scans. The five UDI ports use
dedicated header nets. GPIO bits 0–2 drive the onboard RGB LED.
The UDI build applies pull-downs to TCK/nTRST and pull-ups to TMS/TDI.

Inputs pass through system-clock synchronizers. TDO changes following the sampled
TCK falling edge. Each high and low TCK phase must last at least eight system
clocks: use 1 MHz initially with the 32 MHz Tang clock. The UDI input pad paths
terminate at synchronizer first stages and are constrained as asynchronous;
there is no separate TCK clock domain inside the design.

## PPB and ASE RAM wiring

The owning CPU reaches the UDI registers and ASE RAM through its private APB4
matrix. A two-input private BIU sequences fetch and data requests into a single
AHB5-to-APB4 bridge. The TAP loader and debug-entry sequencer share a 12-bit
APB4 port at the ASE RAM slave. This port works during local CPU reset. The RAM selector
finishes the current transfer before switching ports and defers debug accesses
during a private CPU TAS reservation.

## TAP and loader

The TAP starts directly in emulation mode with IDCODE selected. Capture-IR
returns `0xEFFD` and scans shift LSB first. Capture-DR under IDCODE loads the
32-bit value from `J2CoreConfig.udiIdcode`. The Tang generator passes the board’s
UDI IDCODE, default `0x04A3200F` (project-local part `0x4A32`, manufacturer
code `0x07` in bits 11:1). Override the value at build time with
`J2_UDI_IDCODE=0x14A3200F make BOARD=tang-primer-udi fpga`. The value is fixed
in the generated RTL. Bit 0 must be one and OpenOCD reserves `0xFFFFFFFF` as
its end-of-chain marker.
Four-bit commands, eight-bit TI scans and full 16-bit scans are supported. For
example, BREAK can be shifted as four bits `0xC`, eight bits `0xCE`, or sixteen
bits `0xCEFF`. Command decoding uses SDIR[15:12]; low bits are retained but do not
change the command family. Side effects occur only when the complete SDIR value
changes. Reissue BREAK through BYPASS first.

| Command nibble | Function |
|---|---|
| `2` | J2 status, fixed 32-bit DR; leaves the mailbox untouched |
| `5` | Begin a contiguous ASE RAM upload |
| `6` | Release UDI core reset |
| `7` | Request safe core reset and hold it |
| `8` | Queue ASE boot entry after reset release |
| `C` | Queue a live forced break |
| `E` | Read-only 32-bit IDCODE, including the OpenOCD instruction `0xEFFD` |
| `F` | One-bit BYPASS |

Other commands have no execution side effects. This is a documented J2 hardware
profile, not a claim of compatibility with proprietary Renesas monitor binaries.

Under data-mode commands, a status scan with captured bit 0 set selects SDDR for
the next scan. Poll with three DR bits; then exchange exactly 32 bits. Update-DR
returns to status polling. An incomplete data scan does not transfer a word.
The normal scan-status identifier is `0x4A320000`, with readiness in bit 0.
IDCODE and BYPASS scans preserve loader and mailbox contents. TAP reset selects IDCODE and
aborts an incomplete upload, but preserves completed images and mailbox words.

Upload uses packer 1: `(startOffset << 16) | inclusiveLastWordOffset`. The current
image must start at zero, cover at least offsets 0 through 0x40, and end on an
aligned word no later than 0xFFC. Immediately after ASERAM WRITE, shift the
control word in one 32-bit DR scan. For each subsequent big-endian image word,
poll SDSR until bit 0 is set, then shift the word through SDDR. A host that
polls before sending the control word can also use the selected SDDR transfer.
Readiness falls until each RAM write completes. See the
[recovered Renesas loader sequence](../../J2_Ref/SuperH_DebugSpec/OUT/MONITOR_LOAD.md).
Image-valid becomes true only after the final successful write.
Starting a new upload clears image-valid and transport errors. Uploads during
pending monitor entry or monitor execution are rejected. Upload while the application runs or the
core is held reset is supported.

Reset-and-boot sequence: RESET ASSERT, upload, BOOT, RESET NEGATE. The normal
reset-vector PC/SP reads initialize application context, then entry occurs before
the first application instruction is admitted. BOOT does not release reset.
Live attach uploads and issues BREAK without resetting the application. Board
reset always wins; transport and RAM remain accessible during local UDI reset.
System reset invalidates the image. RAM contents themselves survive reset.

## ASE vectors and saved context

Each core reads its private ASE header at `0xE0010000` using the byte order
selected at local reset release.

| Offset | Use |
|---|---|
| `+0x00` | Boot and forced-break handler address |
| `+0x04` | Initial ASE stack pointer |
| `+0x20` | Reserved software-break handler pointer |
| `+0x24` | ASE hardware-breakpoint handler pointer |
| `+0x40` | Original R0, written by hardware before entry |

The monitor reports `0x42524B0C` for boot and forced breaks and `0x42524B04`
for a hardware breakpoint. Both handlers use the same saved context and GO protocol.

The handler must be halfword-aligned within ASE RAM. The stack must be
word-aligned above the RAM base and at or below `0xE0011000`. Invalid pointers
set the execution error and keep `debug.hold` asserted until local reset.
Images using the temporary executable-stub layout must be rebuilt with the
restored header and used with the matching FPGA image.

A forced break waits for an instruction boundary outside a delay slot and active
exception entry. `debug.hold` freezes the microsequencer and suppresses new ID
operations, instruction fetches and decode-side effects. The pipeline continues
advancing bubbles so older EX/MA/WB effects and deferred register-file writes
complete. The controller counts five accepted pipeline slots, then also waits for
memory, fetch, TAS reservations and the multiplier to become idle. A synchronous
fault discovered during drain takes priority: hold is released so the normal
exception fabric can service it, leaving the break pending.

After drain, the controller saves the unissued instruction's PC, committed SR
and R15 in private registers. Its ASE RAM bus client reads the handler and stack
pointers and writes R0 at +0x40. A context-swap pulse to the architectural and
register-file owners selects the handler and ASE stack while preserving the
committed application SR. Interrupt acceptance stays gated by `aseMode`. The controller
refills the current instruction and prefetch buffers before releasing hold and
restarting instruction selection. The application stack and VBR are unchanged.
A branch and its delay slot finish together. BREAK wakes SLEEP.

In ASE mode, `0x004B` requests the reverse hold/drain sequence without a delay
slot. Once older monitor effects complete, saved PC/SR/SP are restored and both
fetch stages are refilled. It remains illegal outside ASE mode, in a branch delay
slot, or when UDI is disabled. An odd saved PC sets the execution error and holds
the core until reset. The monitor saves/restores all other registers.

`aseMode` remains set during monitor execution. Application interrupts stay
pending without acknowledgement and UBC observation is suppressed. The normal
exception microsequencer still handles application exceptions; ASE entry and
return use the separate hold controller. A stalled bus or fatal exception entry
can prevent completion, so the host must poll status and wait for the mailbox
notification rather than assuming that BREAK completed.

## PPB debug registers

All registers use aligned 32-bit accesses at `0xE0000100` when UDI is enabled.
This window faults in a core built without UDI. Reserved words read zero.
Partial writes return an APB error.

| Offset | Register | Access |
|---|---|---|
| `0x00` | SDIR | Read-only, low 16 bits |
| `0x04` | SDSR | Bit 0: 1 host owns SDDR; CPU writes 1 to hand over |
| `0x08` | SDDR | CPU reads/writes while bit 0 is zero |
| `0x0C` | J2 status | Read; write bit 4 to clear transport error |
| `0x10` | Saved application PC | Read; writable in ASE mode |
| `0x14` | Saved application SR | Read; writable in ASE mode |
| `0x18` | Saved application R15 | Read; writable in ASE mode |

J2 status is also available through instruction 2: bit 0 image-valid, bit 1 UDI
reset hold, bit 2 ASE mode, bit 3 pending entry, bit 4 transport/execution error,
bit 5 upload/header pending, bit 6 core reset active, bit 7 entry/return in progress.
Execution errors clear on core reset. CPU access to SDDR does not acknowledge a
host word automatically: firmware writes a reply and then sets SDSR[0]. The host
exchange returns that reply, writes the next input word, and clears SDSR[0].

## ASE monitor commands

`make ase-monitor` produces `build/ase/monitor.shbin` for the SuperH OpenOCD
driver and `monitor.bin` for raw UDI upload. The container starts with two
big-endian longwords giving the ASE-relative section offset (zero) and byte
length. The payload starts with the ASE vector header. For a little-endian CPU,
use `make J2_ENDIAN=little ase-monitor` and upload `build/little/ase/monitor.shbin`.
Upload in file-byte order. A completed image survives local reset, so replace it
when changing the CPU strap. Memory commands transfer CPU-native values for RAM and instruction memory.
For word accesses to the UDI and ASE breakpoint registers at `0xe0000100–0xe00002ff`,
the monitor converts the fixed LE registers to numeric OpenOCD values in either CPU mode.
For other device registers, a BE debugger must apply the register byte order for
16- and 32-bit accesses.

Command bits 23–16 select the operation. Bits 31–24 carry the parameter.
Each following operand or result takes one 32-bit mailbox exchange. Block
end addresses name the **start of the last unit**, inclusive.

| Command | Parameter | Exchanges after the command |
|---|---|---|
| 0 GET VERSION | — | Read `0x54471020` |
| 1 WRITE MEMORY | Width | Send address, then data |
| 2 READ MEMORY | Width | Send address, then read data |
| 3 WRITE BLOCK | Width | Send start, end, then one data word per unit |
| 4 READ BLOCK | Width | Send start, end, then read one word per unit |
| 5 WRITE REGISTER | Frame index | Send value |
| 6 READ REGISTER | Frame index | Read value |
| 7 EXEC INSN | — | Send one opcode, input word, then read output word |
| 8 EXEC SEQUENCE | Opcode count | Send each opcode, input word, then read output word |
| 9 GO | — | Resume from the saved frame |

Width 0 selects a byte, 1 selects a halfword and larger values select a
longword. Writes carry a byte or halfword in the most significant bits.
Reads return unsigned, right-aligned values. Commands 7 and 8 accept each
16-bit opcode in the high half. The monitor appends RTS and its NOP delay slot.
R4 points at SDDR with the input value, and R5 points one word past it.
Sequences must return and preserve SP, PR, GBR, VBR and the monitor's operating
mode. Scratch registers may be used across the sequence. Counts 0–255 fit the
allocated buffer. An empty sequence returns its input.

### Saved context

The 23-longword frame begins at `0xE0010FA4` with the supplied initial SP.
Indices 0–7 are R0–R7, 8 is SR, 9 is GBR, 10 is VBR, 11 is PC, 12 is PR,
13 is MACH, 14 is MACL, and 15–22 are R8–R15. Commands 5 and 6 edit and read
these RAM words. On GO the firmware restores the saved PC
with `0x0E8B`, restores SR with `LDC.L @R15+,SR`, and writes application
R15 to its PPB return register before `0x004B`. Frame edits remain staged
until the return sequence.

| Encoding | J2 behavior in ASE mode |
|---|---|
| `0x0n9B` | Copy the saved application PC into Rn |
| `0x0n8B` | Copy Rn into the saved application PC |
| `0x4F03` | Ordinary SH-2 `STC.L SR,@-R15` pushes the live SR |
| `0x4F07` | Ordinary SH-2 `LDC.L @R15+,SR` restores the edited SR |

Both PC instructions use bits 11–8 for Rn and access the same latch as
PPB offset `0x10`. They raise an illegal-instruction exception in application
mode. On entry, the live SR contains the pre-break application status.
Explicit `LDC` and `LDC.L` writes to SR in ASE mode update the return SR.
Arithmetic flag changes and private fault recovery leave the return SR intact.
J2 continues to switch to the private stack in hardware and to expose the
application SP at PPB offset `0x18`. XsSight's SH-2A prologue copies the live
application SP before switching stacks in firmware. [Family comparison](../../J2_Ref/SuperH_DebugSpec/OUT/MONITOR_PROTOCOL.md#34-ase-entry-encodings-across-architectures).

### Command faults

The monitor installs private exception vectors while handling commands and
restores the application's VBR on GO. An alignment error, bus error, rejected
operand or unsupported command latches `0xBAD00000` at `0xE0010044`. A
faulted read or instruction execution replies with that word. A failed write
posts it for the next exchange. After a fault within a valid block the monitor
completes the remaining handshakes and skips further bus accesses. A reversed
range or an end unreachable at the specified width is rejected after the end
address. Earlier successful writes in a block remain visible.

A host can clear the latch with a 32-bit write of zero before an operation and
read it afterwards to distinguish a fault from a valid data word of the same
value. The existing OpenOCD drivers do not inspect this J2-specific latch.
Entry also clears it. Memory commands protect the active monitor image,
workspace, stack, and SDDR ownership handshake against writes. The routine
uses a private ASE stack for exception frames. A bus transfer that never
completes still stalls the core.

## Validation

The pin-level simulation uses independent, varied TCK phase lengths and waited
external memories. It checks short/full scans, BYPASS, invalid/partial uploads,
TAP-reset retention, reset-held loading, no application instruction before BOOT
entry, live context/stack preservation, repeated BREAK/return, upload rejection
inside ASE, SLEEP wake-up, nonzero general/special register restoration,
interrupt deferral until monitor return, and invalid handler/stack pointer
recovery through reset. Sequencer tests check restart at a fresh instruction
boundary. The native CPU/SoC and full RTL suites also cover UDI-disabled builds.

Single-step, watchpoint stops, application UBC exception delivery, software breakpoint opcodes
and multicore TAP chaining remain in the
[overall plan](udi-debug-plan.md) and [controller plan](ase-ubc-plan.md).

The single-core Tang hardware-breakpoint build meets 32 MHz timing with
+3.065 ns setup and +0.132 ns hold slack. It uses 15,927/19,600 LUTs,
6,637 registers, 53/64 9K BRAMs and 10/16 32K BRAMs. The SpinalHDL suite
passed all 191 tests. The test log is `build/logs/ase-hbc-spinal-test.log`.

### Physical FT232H results

Tang Dynasty programmed the configuration SPI flash with verification enabled
and reloaded the FPGA from flash. At 1 MHz, SuperH OpenOCD read `0x04A3200F`
both during chain discovery and with an explicit `0xEFFD` instruction.

The Tang TAP returned Capture-IR `0xEFFD` at 100 kHz and 1 MHz. Shifting
`0xB` through BYPASS in four clocks returned `0x6`.

At 1 MHz both the installed and reference SuperH drivers exercised commands
0–9 against the packaged Tang image. Coverage included all 23 register
indices, byte lanes, inclusive blocks, the 255-opcode sequence, and recovery
from a bus fault during an injected instruction. Direct instruction tests
checked saved-PC moves between different Rn operands, PPB alias coherence,
SR stack saves, both explicit SR load forms and SR preservation across RTE. The reference driver also
used its native memory and register commands. GO, a live BREAK with marker
`0x42524B0C`, and a second GO left J2 running with status `0x01`.
The same command tests passed over remote-bitbang RTL simulation. The CPU
simulation separately observed application execution at an edited PC with
edited SR and SP, and verified application vector 4 for both saved-PC opcodes.

To repeat the command test, configure the SH OpenOCD target as `j2.cpu`,
select `build/ase/monitor.shbin` as its monitor, and run `init` followed by
`source sw/ase/test-openocd.cfg` from the repository root. The script uses
the final 16 bytes below the ASE stack reservation as scratch and returns the
CPU to the application. Physical traces for this instruction revision are in
`build/udi/tang-primer/probe/native-pc-commands.log` and
`build/udi/tang-primer/probe/native-pc-reference.log`.

The hardware-breakpoint test exercises all seven ASE instruction comparators
against an SRAM loop. The CoreMark regression checks forced and hardware breaks
during execution and within a CMT interrupt handler, and GDB register reads and
resumes across SRAM, XIP and SDRAM runs. The Tang console supplies the benchmark
CRCs independently of the debugger. [CoreMark regression commands and expected
results](coremark.md#tang-udi-breakpoint-regression)
