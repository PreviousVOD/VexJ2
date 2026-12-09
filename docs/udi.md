# J2 UDI TAP and ASE entry

The optional `J2CoreConfig(udiEnabled = true)` adds a 16-bit H-UDI emulation
TAP, a monitor loader, a software mailbox and precise forced-break and hardware-breakpoint entry/return.
It is independent of `exposeDebug`, which only exposes observation signals.
On the single-core Tang Primer, FT232H tests of JTAG Transport cover monitor upload,
all ten ASE commands, fault recovery, live BREAK and instruction breakpoints.
On the ATK-S6-PRO, Tunneled Transport exposes the same operations through
the FPGA programming cable. [ATK-S6-PRO build and test instructions](#udi-over-the-fpga-programming-cable).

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

From the repository root, start a SuperH-capable OpenOCD with the Tang board profile.

```sh
openocd -f fpga/tang-primer-udi/udi-openocd.cfg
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
Readiness falls until each RAM write completes. [Loader implementation](../spinal/src/main/scala/j2/core/udi/J2Udi.scala).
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
fetch stages are refilled. The context swap clears faults from the old context.
A failed read of the resume instruction stays pending through the successor
prefetch and takes priority if both reads fail. Vector 9 stacks the address of
the affected halfword. Executing `0x004B` outside ASE mode, in a branch delay
slot, or with UDI disabled raises an illegal-instruction exception. An odd saved
PC sets the execution error and holds the core until reset. The monitor
saves/restores all other registers.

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
application SP at PPB offset `0x18`. [Monitor entry and return](../sw/ase/entry.S).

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

## UDI over the FPGA programming cable

On the ALIENTEK ATK-S6-PRO X16, the same FTDI cable programs the FPGA and
debugs the CPU. The opt-in debug image uses `BSCAN_SPARTAN6(JTAG_CHAIN=4)`.
Selecting USER4 (`0x1B` in the six-bit FPGA IR) makes each FPGA DR scan carry
one H-UDI IR or DR operation. The sequencer drives the same H-UDI scan
registers and loader as JTAG Transport. [Transport design and wire vectors](udi-debug-plan.md#wire-format).

Run from the repository root. Set `J2_ENDIAN` to match the FPGA image and
monitor. Big-endian is the default. The FTDI product string below selects the
tested cable. The board profile defaults to the Adafruit FT232H and accepts
`OPENOCD_INTERFACE` for another adapter configuration.

```sh
export OPENOCD_FTDI_DESCRIPTION='FTDI JTAG Cable'
export J2_ENDIAN=little
make BOARD=atk-s6-pro fpga-udi ase-monitor
make BOARD=atk-s6-pro fpga-udi-program
```

The programming target loads volatile FPGA SRAM. Big-endian outputs are under
`build/` and little-endian outputs under `build/little/`. Within each tree,
the bitstream is `atk-s6-pro/udi/ise/j2_atk_s6_pro.bit`. Stock OpenOCD uses
the raw `ase/monitor.bin`. The SuperH driver uses the packaged `ase/monitor.shbin`.

To package the little-endian bitstream for the W25Q128 configuration partition,
run ISE PROMGen from the repository root. The first MiB is reserved for FPGA
configuration. The application starts at flash offset `0x100000`.

```sh
udi=build/little/atk-s6-pro/udi
mkdir -p "$udi/flash"
promgen -spi -p mcs -s 1024 -u 0 "$udi/ise/j2_atk_s6_pro.bit" -o "$udi/flash/j2_atk_s6_pro"
```

For an IDCODE and framing check, run the smoke script. For a full raw JTAG
regression, run `udi-test`. It checks malformed-frame recovery, CPU reset hold,
monitor upload, BAR3, all ten monitor commands, and resume. To check power-up
RAM contents, call `atk_udi_initial_ram_test` immediately after FPGA
configuration, before the command regression writes scratch RAM. The example
uses the little-endian image.

```sh
openocd -f fpga/atk-s6-pro/program.cfg -f fpga/atk-s6-pro/udi-user4.cfg \
  -c 'adapter speed 500' -c init -c atk_udi_smoke -c shutdown
openocd -f fpga/atk-s6-pro/program.cfg -c init -f fpga/atk-s6-pro/udi-test.cfg \
  -c 'atk_udi_initial_ram_test build/little/ase/monitor.bin' -c shutdown
for khz in 500 1000; do
    make BOARD=atk-s6-pro udi-test UDI_KHZ="$khz" || exit 1
done
```

### SuperH OpenOCD and GDB on ATK-S6-PRO

Use an OpenOCD executable that supports the `sh` target and its `-tunnel-ir`
option. The Make target uses `openocd` on `PATH` by default. Set `SH_OPENOCD`
to select another executable. The profile binds `j2.cpu` to `xc6slx16.tap`
with `-tunnel-ir 0x1b`. On `init` the driver uploads the matching monitor and
halts at the reset vector. The test checks saved registers, endian byte lanes,
a hardware breakpoint, live halt and reset-halt, then resumes the application.
[Target profile](../fpga/atk-s6-pro/udi-openocd.cfg) and [native regression](../fpga/atk-s6-pro/udi-target-test.cfg).

```sh
for khz in 500 1000; do
    make BOARD=atk-s6-pro udi-target-test UDI_KHZ="$khz" || exit 1
done
```

For an interactive session, start `"${SH_OPENOCD:-openocd}" -f fpga/atk-s6-pro/udi-openocd.cfg`.
Open the matching `atk-s6-pro/rom/main.elf` in SH GDB and connect with
`target remote localhost:3333`. To leave the CPU running after a breakpoint,
delete the breakpoint and issue `monitor resume` before `detach`. The recorded
BE and LE runs include the independent raw UDI status check. [Board acceptance results](udi-debug-plan.md#xilinx-acceptance).

### Vendor and board findings

| Board | Fabric interface and outer instruction | Evidence and remaining check |
|---|---|---|
| Xilinx ATK-S6-Pro, XC6SLX16 | `BSCAN_SPARTAN6`. The XC6SLX16-FTG256 BSDL gives a 6-bit IR and USER4 **`0x1B`**. | The full 32 MHz SoC fits with the Spartan-6 memory backend. The monitor and raw USER4 scans passed over FTDI at 500 kHz and 1 MHz. [Fit results](udi-debug-plan.md#spartan-6-fit) and [programming profile](../fpga/atk-s6-pro/program.cfg). |
| Xilinx Wukong V1, XC7A100T | `BSCANE2(JTAG_CHAIN=4)`. The part BSDL gives a 6-bit IR and USER1–4 values `0x02`, `0x03`, `0x22`, `0x23`. The primitive provides select, capture, shift, update, reset, TCK, TDI and fabric TDO. | Documented interface. USER4 leaves the Vivado debug hub on its default USER1. Check `C_USER_SCAN_CHAIN` in builds that override it. Enable UDI in this board build. [AMD primitive guide](https://docs.amd.com/r/2025.1-English/ug953-vivado-7series-libraries/BSCANE2) and [debug hub chain selection](https://docs.amd.com/r/en-US/ug908-vivado-programming-debugging/Changing-the-BSCAN-User-Scan-Chain-of-the-Debug-Core-Hub). |
| Gowin Tang Primer 25K, GW5A-25B | Designer supplies `IDE/data/ipcores/gw_jtag.v`. `GW_JTAG` has ER1/ER2 enables and TDO inputs, TCK/TDI, a combined shift/capture signal and update. OpenOCD assigns USER1 `0x42` and USER2 `0x43` in an 8-bit IR. | Designer 1.9.11.03 Education routed an 8-bit probe and generated a bitstream for `GW5A-LV25MG121NC1/I0`. The four primitive pad ports landed on dedicated TCK C1, TMS B1, TDI A3 and TDO A2. Confirm the selected ER, capture/shift timing and bit alignment on this silicon. The published hardware result for the two opcodes is on GW2AR-18. [OpenOCD Gowin driver](https://www.openocd.org/doc/doxygen/html/gowin_8c_source.html), [LiteX wrapper](https://github.com/enjoy-digital/litex/blob/master/litex/soc/cores/jtag.py) and [GW2AR-18 hardware test](https://retroramblings.net/?p=2042). |
| Anlogic original Tang Primer, EG4S20BG256 | TD provides `EG_PHY_CONFIG` with `jtck`, `jtms`, `jtdi`, `jshift`, `jupdate`, `jrstn`, two `jscanen` outputs and two `jtdo` inputs. The outer IR is 8 bits. TD's programming SVF reads FPGA ID `0x0A014C35` with instruction `0x06`. | TD 4.6.64949 routed an 8-bit probe and generated a bitstream. Its physical netlist (`write_pnl`) shows connections to `jtck`, `jtdi`, `jshift`, `jscanen0` and `jtdo0`. The bundled `cw/tap.v` shows how ChipWatcher uses both scan selects. The bundled simulation model implements global reset only. The USER opcode for each select and its timing still need an EG4 instruction table or a known ChipWatcher scan trace. [Eagle primitive declaration](https://github.com/YosysHQ/yosys/blob/main/techlibs/anlogic/eagle_bb.v) and [EG4 dedicated JTAG pin setting](https://dl.sipeed.com/TANG/Primer/HDK/Datasheet/EG4S20_DataSheet_V1.4.pdf#page=24). |

### USB cable support in OpenOCD

The SuperH OpenOCD executable at `d7222e63b` has **neither native USB cable
driver** in its `adapter list`. Its `gowin` PLD driver handles FPGA commands
after an adapter has established JTAG communication. Both native USB protocols
already have open-source implementations usable on Linux. A local build of
openFPGALoader v0.13.1 listed `gwu2x 0x33aa:0120` and
`anlogicCable 0x0547:1002` with `--list-cables`. Neither adapter was attached
during this check, so a physical scan remains unverified.
[OpenOCD adapter commands](https://openocd.org/doc/html/Debug-Adapter-Configuration.html)
and [Gowin PLD driver](https://www.openocd.org/doc/doxygen/html/gowin_8c_source.html).

| USB adapter | Existing driver | Implication for SuperH OpenOCD on Linux |
|---|---|---|
| Gowin GWU2X / PL-U2X-Cable, `33aa:0120` | Gowin MCU Designer ships a vendor OpenOCD that debugs through GWU2X. Its PicoRV32 example uses `board/gowin_u2x_pico.cfg`. openFPGALoader also supplies the libusb `gwu2x` backend, including TMS sequences, data shifts with TDO readback and clock selection. | Use the GMD adapter as a donor if its matching source is available, or port the published libusb implementation. The local Gowin installation contains Designer and Programmer. GMD's target config alone cannot add the adapter to the SH binary. [GMD guide, table 10-9](https://cdn.gowinsemi.com.cn/SUG549E.pdf#page=139), [GWU2X USB identity](https://cdn.gowinsemi.com.cn/UG1003E.pdf#page=8) and [GWU2X driver source](https://github.com/trabucayre/openFPGALoader/blob/master/src/gwu2x_jtag.cpp). |
| Original Anlogic USB cable on Tang Primer, `0547:1002` | openFPGALoader's libusb `anlogicCable` backend explicitly opens this VID/PID and implements clock control, TMS and data shifts with readback. Current upstream also probes `336c:1002`. | Use this backend as the reference for the original cable. Anlogic's own OpenOCD fork has an `al_link` adapter, but the checked revision builds it for Windows/CyUSB only and defaults to `336c:1001`. It accepts a VID/PID override. Even the speed table differs: command byte `0x14` denotes 1 MHz for the original cable and 2 MHz for the vendor driver's default device. [Original Primer USB identity](https://wiki.sipeed.com/soft/Tang/en/Analogic/Tang_primer/getting-started/installing-USB-Driver/linux.html), [original cable driver](https://github.com/trabucayre/openFPGALoader/blob/master/src/anlogicCable.cpp), [vendor adapter source](https://github.com/AnlogicInfo/al_openocd/blob/3580f4327d61a5a8d78462c8caa96ee8e28ca4d4/src/jtag/drivers/al_link.c) and [vendor build conditions](https://github.com/AnlogicInfo/al_openocd/blob/3580f4327d61a5a8d78462c8caa96ee8e28ca4d4/configure.ac#L375-L387). |

**Identify the 25K Dock separately.** Sipeed lists a BL616 onboard. The J2
build used Programmer cable index **5** and logged `Gowin USB Cable(WINUSB)`.
Programmer 1.9.11.03 lists **0** for GWU2X and **1** for FT2CH. The log
establishes the working Programmer mode, but gives no USB VID/PID.
openFPGALoader's `tangprimer25k` board preset selects `ft2232`. That preset
alone cannot identify a standalone Gowin cable or the firmware interface used
in the J2 test. Record the attached unit's USB descriptors before selecting a
backend. [J2 board flow](../fpga/tang-primer-25k/build.tcl),
[Gowin cable modes](https://cdn.gowinsemi.com.cn/SUG502E.pdf#page=20),
[Sipeed debugger list](https://wiki.sipeed.com/hardware/en/tang/common-doc/update_debugger.html)
and [openFPGALoader board presets](https://github.com/trabucayre/openFPGALoader/blob/master/src/board.hpp).

For a cable-only test, release the vendor programmer's USB handle and use the
command matching the enumerated cable. These commands read the physical FPGA
ID independently of the UDI bitstream. The expected IDs for the two project
boards are `0x0001281B` (GW5A-25B) and `0x0A014C35` (EG4S20).

```sh
# GWU2X attached to the GW5A-25B
openFPGALoader -c gwu2x --freq 1000000 --detect
# Original Tang Primer onboard Anlogic cable
openFPGALoader -c anlogicCable --freq 1000000 --detect
```

For GDB, the shortest integration into the SH fork is an OpenOCD adapter
that reuses the cable's scan and readback operations. An XVC bridge is another
option if the USB drivers should live in a separate process. openFPGALoader's
stock XVC server has no active case for either cable, and the two backends
lack the combined `writeTMSTDI` operation that server calls. A bridge therefore
requires implementation beyond enabling the two cable names.
[XVC server cable selection and shift handling](https://github.com/trabucayre/openFPGALoader/blob/master/src/xvc_server.cpp).
