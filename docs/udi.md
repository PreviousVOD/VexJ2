# J2 UDI TAP and ASE entry

The optional `J2CoreConfig(udiEnabled = true)` adds a 16-bit H-UDI emulation
TAP, a monitor loader, a software mailbox and precise forced-break entry/return.
It is independent of `exposeDebug`, which only exposes observation signals.
On the single-core Tang Primer, physical FT232H tests pass for monitor upload,
ASE boot entry, GET VERSION, GO, and live BREAK.

## Tang build and wiring

Run `make udi-sim` for the pin-level CPU simulation, `make ase-monitor` for the
small diagnostic monitor, and `make tang-udi` for the routed 32 MHz Tang image.
Set `TD_HOME` to the installed Tang Dynasty directory for the FPGA build.
`J2_UDI=1 make verilog-fpga` is the equivalent unbundled FPGA build.
None of these targets programs hardware. Ordinary Tang builds leave UDI disabled.

`make tang-udi` copies the bitstream, timing/resource reports and diagnostic
monitor into `build/udi/tang-primer/`. It also uses the normal Tang build directories;
use the bundled bitstream when ordinary builds have subsequently overwritten them.

Wire the FT232H MPSSE low byte (ADBUS) to the Tang Primer side headers.
When several FTDI cables are connected, select the Tang probe explicitly.
The tested Adafruit FT232H uses `ftdi vid_pid 0x0403 0x6014`,
`adapter serial 0ABCDEF`, and `ftdi channel 0` in OpenOCD.
The header pin numbers and FPGA balls are on sheet 2 of the
[board schematic](LicheeTang+RV.pdf).

| FT232H | UDI signal | Tang net | Header pin | FPGA ball | Direction |
|---|---|---|---|---|---|
| D0 | TCK | T3_P | J3 pin 6 | N5 | FT232H → Tang |
| D1 | TDI | T3_N | J3 pin 8 | P5 | FT232H → Tang |
| D2 | TDO | T11_N | J3 pin 10 | T7 | Tang → FT232H |
| D3 | TMS | T11_P | J3 pin 12 | R7 | FT232H → Tang |
| D4 | nTRST | B13_N | J2 pin 26 | C15 | FT232H → Tang |
| GND | Ground | GND | J3 pin 14 | — | Common ground |

Use 3.3 V signaling and drive D4 high during scans. The five UDI ports use
dedicated header nets, leaving all 32 GPIO bits available to software.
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

The TAP starts directly in emulation mode. It does not implement a separate
boundary-scan TAP or IDCODE. Capture-IR returns `0xEFFD`; scans shift LSB first.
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
| `F` | One-bit BYPASS |

Other commands have no execution side effects. This is a documented J2 hardware
profile, not a claim of compatibility with proprietary Renesas monitor binaries.

Under data-mode commands, a status scan with captured bit 0 set selects SDDR for
the next scan. Poll with three DR bits; then exchange exactly 32 bits. Update-DR
returns to status polling. An incomplete data scan does not transfer a word.
The normal scan-status identifier is `0x4A320000`, with readiness in bit 0.
BYPASS preserves loader/mailbox contents. TAP reset returns SDIR to BYPASS and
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

The header in each core's private `0xE0010000` RAM contains big-endian pointers:

| Offset | Use |
|---|---|
| `+0x00` | Boot and forced-break handler address |
| `+0x04` | Initial ASE stack pointer |
| `+0x20` | Reserved software-break handler pointer |
| `+0x24` | Reserved UBC-break handler pointer |
| `+0x40` | Original R0, written by hardware before entry |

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
register-file owners selects the handler, ASE stack and SR=0xF0. The controller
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

## Diagnostic firmware and validation scope

`sw/ase` builds a 224-byte diagnostic image with the ASE pointer header.
It preserves general/special registers, posts `0x42524B0C`, implements GET VERSION
(command 0, response `0x54471020`) and GO (command 9), and responds `0xBAD00000`
to other commands. Commands occupy bits 23:16 of the input word. This image tests
the transport and entry contract; it is not the complete ten-command debugger
monitor. With OpenOCD connected to the simulated TAP through remote bitbang,
both the installed SuperH driver and the reference driver uploaded 224 bytes
with control word `0x000000DC`, received the break marker and version, and
completed examination. The reference driver's subsequent UBC reads returned
the diagnostic monitor's unsupported-command response. GDB register/memory
access remains unverified.

The pin-level simulation uses independent, varied TCK phase lengths and waited
external memories. It checks short/full scans, BYPASS, invalid/partial uploads,
TAP-reset retention, reset-held loading, no application instruction before BOOT
entry, live context/stack preservation, repeated BREAK/return, upload rejection
inside ASE, SLEEP wake-up, nonzero general/special register restoration,
interrupt deferral until monitor return, and invalid handler/stack pointer
recovery through reset. Sequencer tests check restart at a fresh instruction
boundary. The native CPU/SoC and full RTL suites also cover UDI-disabled builds.

The `+0x20`/`+0x24` slots are present in the image format but are not selected by
hardware yet. ASE UBC precise stop requests, application UBC exception delivery,
software breakpoint opcodes, the full monitor protocol, memory-fault recovery,
host-driver integration and multicore TAP chaining remain in the
[overall plan](udi-debug-plan.md) and [controller plan](ase-ubc-plan.md).

Validation logs for the restored hold implementation are under
`build/logs/udi-restore-hold-*.log`.
The packaged Tang bitstream is `build/udi/tang-primer/j2_tang_primer.bit`;
the matching monitor, timing and area reports are alongside it.

The Tang build with the FT232H side-header connections meets 32 MHz timing
with +3.606 ns setup and +0.083 ns hold slack. It uses 15,625/19,600 LUTs,
6,630 registers, 53/64 9K BRAMs and 10/16 32K BRAMs. Tang top-level simulation
verified nTRST, Capture-IR (0xEFFD) and one-bit BYPASS on the dedicated ports.
The preceding private BIU revision passed all 191 SpinalHDL tests, including APB port contention, per-core RAM isolation, UDI entry and
return, and multicore CoreMark. Both SuperH OpenOCD builds examined the
refactored core in simulation. Raw JTAG scans verified GO followed by live BREAK.

### Physical FT232H results

The packaged image returned Capture-IR `0xEFFD` at both 100 kHz and 1 MHz.
Shifting `0xB` through BYPASS in four clocks returned `0x6`. Earlier scans of
the same image returned all ones. The successful run followed a volatile
reload with Tang Dynasty `download -mode jtag -spd 1` on the configuration
cable. The cause of the earlier failures remains undetermined.

At 1 MHz the reset-held status was `0x42`. OpenOCD uploaded all 224 bytes into
ASE RAM, released reset, and received the boot break marker `0x42524B0C`
and GET VERSION response `0x54471020`. GO returned status `0x01`. A live
BREAK then returned the same marker and version. The installed and reference
SuperH drivers each completed target examination. The reference driver's UBC
reads returned the diagnostic monitor's unsupported-command value `0xBAD00000`.
After the final GO the CPU left ASE mode with the monitor image still valid.

The physical traces are under `build/udi/tang-primer/probe/` in
`physical-monitor.log`, `physical-installed.log`, `physical-reference.log`,
and `final-resume.log`.
