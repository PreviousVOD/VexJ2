# Tang Primer 25K FPGA target plan

The Tang Primer 25K SoC and its 64 MiB SDRAM target are implemented on the Rev B
FPGA and 60033 Dock. The single-core design (32 MHz default, 25 MHz optional) uses the same SpinalHDL BMB SDRAM
controller as the original Tang Primer, with an adapter for the x16 data bus
and the module's two ranks. The 25K composes its own bus matrix and peripherals,
implements the Tang Primer interrupt map and runs the common XIP loader. The first 1 MiB of onboard flash
is reserved for configuration and the application starts at offset 1 MiB. [Build and qualification instructions](fpga-build.md#tang-primer-25k-with-gowin)

## Hardware inputs

- The local schematics are `../J2_Ref/Tang_Primer_25K_52300_Schematic.pdf` and
  `../J2_Ref/Tang_Primer_25K_Dock_60033_Schematic.pdf`. The Dock labels FPGA UART
  RX on B3 and TX on C3. Use the core and Dock schematics together when mapping the
  40-pin header to package balls. [Sipeed board documentation](https://wiki.sipeed.com/hardware/en/tang/tang-primer-25k/primer-25k.html)
- The user confirmed the standard module. Two 32 MiB ranks share a 16-bit data
  bus with two byte masks and a single rank-select pin. The reference design uses
  13 row bits, two bank bits and nine column bits per rank. Use its port list and
  physical constraints to cross-check the board pin map. [SDRAM module reference](https://github.com/ZiyangYE/LicheeTang25k_SDRAM)
- The fitted FPGA is revision B. The installed Gowin shell accepted
  `set_device -name GW5A-25B GW5A-LV25MG121NC1/I0`. Use this selection in the
  board Tcl. The B device provides 180 Kbit of distributed RAM (SSRAM) and
  1008 Kbit of block RAM (BSRAM). [Gowin GW5A data sheet, table 1-1](https://cdn.gowinsemi.com.cn/DS1103E.pdf#page=12)
- The installed Gowin tree is `/home/imi415/Softwares/Tools/Gowin`. A read-only
  `Programmer/bin/programmer_cli --cable-index 5 --scan` reached one FPGA with ID
  `0x0001281B`. Select `GW5A-25B` explicitly when programming because the scan
  returns several candidates for that ID.

## Implementation order

1. **Bring up the Gowin flow and the UART.** Add the board entry point, CST,
   SDC, firmware header and Make targets under `fpga/tang-primer-25k/`. Add a
   Gowin Tcl backend under `tools/fpga/` and extend `tools/fpga.py` for
   `GOWIN_HOME`, the Gowin work directory, and the native `.fs` artifact.
   Keep `fpga-plan`, `fpga-rtl`, `fpga` and `fpga-program` consistent
   with the other boards, including the implementation success marker.
   Use `IDE/bin/gw_sh` for builds. On this host it ran headless with the system
   FreeType preload used by `ide.sh`, `QT_QPA_PLATFORM=offscreen` and a writable
   `XDG_CACHE_HOME`. Use the programmer's SRAM programming operation for
   `fpga-program`. Check the selected device and its SRAM programming status.
2. **Add the board-owned SoC and generator.** Compose the existing J2 core,
   AHB fabric, internal ROM/SRAM, SCIF, CMT and PIO. Use the flash-loader boot
   ROM and build the SDRAM/PMOD diagnostic as its own XIP application. Use 32 KiB
   ROM, 32 KiB SRAM at `0x8000`, and SCIF at `0x40001000`, 19,200 baud. Add a
   Gowin clock/reset wrapper with synchronized reset release after clock lock.
   Verify boot ROM and microcode initialization, and record inferred SSRAM and
   BSRAM utilization from the Gowin synthesis report.
   The first board milestone is a repeatable ROM banner after reset. Register
   the profile in the firmware/RTL configuration checks and scope the existing
   `BoardFirmwareSpec` Tang I²C check to the boards that expose it.
3. **Connect external SDRAM to both J2 buses.** Decode 64 MiB at
   `0x80000000–0x83ffffff`, with the second rank starting at `0x82000000`.
   Reuse `J2AhbMemoryEndpoint` and the existing instruction/data memory
   arbitration. Use the original Tang's
   `BmbSdramCtrl` with the Winbond x16 geometry, an extra logical bank bit for
   rank selection and a second physical cycle for each global command. Split a
   J2 word into two 16-bit transfers, preserve byte masks and lane order, and
   complete the AHB request once both halves are accounted for. Register the
   external signals, control DQ output enable across read/write turnarounds and
   derive timing counts from the fitted SDRAM specification and selected clock.
   Constrain the forwarded SDRAM clock and the input/output delays at the pads.
4. **Qualify the target in simulation and on the Dock.** Add a two-rank SDRAM
   model to `board-sim` and run the same ROM used on hardware. Exercise lane
   masks in both endian modes, independent rank contents, row/bank boundaries,
   first and last words, refresh during idle and sustained traffic, and instruction
   fetches from each rank. Check that an access just beyond the window faults in
   simulation. Build through Gowin, review routed setup/hold and I/O timing, then
   load the timing-clean image into FPGA SRAM. Capture the UART result across
   repeated resets. Report the first failing address and expected/actual data on
   a mismatch. Record the exact part revision, clock, pinout, build command,
   timing/utilization reports and UART result in the board guide.

## Acceptance

A clean build from the repository root produces a board-specific `.fs` with
initialized boot ROM and microcode. Simulation demonstrates correct accesses
from both J2 buses. On the connected board the standalone XIP board test distinguishes the two ranks,
retains data across refresh intervals, verifies partial stores, and runs code
from both ranks. Keep the build, timing reports and UART log together under the
board's ignored build directory.
