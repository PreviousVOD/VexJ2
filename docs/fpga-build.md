# FPGA build flows

Select a board for the complete ROM → RTL → synthesis → implementation →
bitstream flow:

```sh
make BOARD=tang-primer fpga TD_HOME=/path/to/TD_4.6.7_Linux
make BOARD=tang-primer-udi fpga      # Tang Primer with the external UDI TAP
make BOARD=wukong-v1 fpga
make BOARD=tang-primer-25k fpga      # Gowin GW5A-25B and 40-pin SDRAM
make BOARD=wukong-v1-quad fpga      # four CPUs, shared DDR/SF3
make BOARD=wukong-v1 fpga-plan       # commands only; no generated files
make BOARD=wukong-v1 fpga-rtl        # ROM and RTL only
make BOARD=wukong-v1 fpga-synth      # Vivado synthesis checkpoint
make BOARD=wukong-v1 fpga-impl       # implement the successful checkpoint
make BOARD=wukong-v1 fpga-program   # volatile JTAG download of the built image
```

`fpga` never programs a device. `fpga-program` uses the default bitstream only
when its implementation completion marker exists. `BITSTREAM=/absolute/path`
selects an explicit image. Programming loads volatile FPGA SRAM. Anlogic runs
synthesis and implementation together through `fpga`. The `fpga-synth` and
`fpga-impl` stages are available for Xilinx and Gowin.

For UART uploads and hardware checks, set `J2_UART_DEVICE` to the host serial
port connected to the board. You can export it once or pass it to Make, for
example `make BOARD=tang-primer-25k J2_UART_DEVICE=/path/to/port xip-upload`.
When running a Python tool directly, `--device PORT` overrides the environment.

`TD_BIN` can select the Anlogic executable directly. `VIVADO_HOME` and `VIVADO_COMPAT_LIB`
select Vivado and its host libraries; `tools/run_vivado.sh` retains the Ubuntu
24 library setup needed by the installed Xilinx tools.

### ISA application payload

The Tang Primer, Tang Primer UDI, Tang Primer 25K, Wukong v1 and Wukong v1
Quad images always include the board boot ROM. On reset it verifies the
application in external flash and enters it at `0x10000020`. Select where the
ISA test runs when building or uploading its payload.

| `ISA_MEMORY` | ISA code and vectors after startup |
| --- | --- |
| `xip` (default) | Execute directly from external flash |
| `sram` | Copy into on-chip BRAM starting at `0x00008000` |
| `sdram` | Copy into external SDRAM or DDR starting at `0x80100000` |

```sh
make BOARD=tang-primer-25k ISA_MEMORY=sram isa-app
make BOARD=tang-primer-25k ISA_MEMORY=sram isa-upload
make BOARD=tang-primer-25k J2_ENDIAN=little ISA_MEMORY=sdram isa-app
```

The packed file is `build/[little/]<board>/app-<ISA_MEMORY>/flash.bin`.
Both RAM variants begin with a flash-resident copy routine. The selected
application boots again after reset. Switching execution memory needs only an
application upload. Match the payload byte order and clock to the FPGA image.
On Wukong these commands use the SF3 application flash.

## Tang Primer 25K with Gowin

`BOARD=tang-primer-25k` targets the GW5A-25B, part `GW5A-LV25MG121NC1/I0`.
The 50 MHz oscillator on E2 feeds a Gowin PLL. The SoC and SDRAM run at
32 MHz by default. The CPU boots after power-on and PLL lock. The active-high S1 button
on H11 resets the SoC. S2 on H10 reads as bit 0 of PIO DATA when pressed.

The 25K wrapper instantiates `J2TangPrimer25KSoc`, which wires its CPU,
AHB/APB buses, memories, peripherals and interrupt sources.
It has 32 KiB of boot ROM at zero, 32 KiB of SRAM at `0x8000`, a four-entry
SCIF FIFO, two CMT channels, PIO, I²C, and the same 12 interrupt sources.
The SPI controller and 4 KiB, two-way XIP cache retain their Tang Primer register
addresses and 32-byte cache lines. [SoC memory map](soc.md#memory-map)

The 8 MiB SPI NOR on the core module is shared with FPGA configuration.
The first 1 MiB (`0x000000–0x0fffff`) holds the FPGA bitstream. The ROM loader
reads and writes the next 1 MiB (`0x100000–0x1fffff`). The application header
at flash offset `0x100000` appears at CPU address `0x10000000`. Standard images
enter at `0x10000020` after the ROM validates their checksum. The fitted XTX
XT25F64 family device reports JEDEC ID `0b4017`. The ROM also recognizes the
schematic's W25Q64 (`ef4017`) and preserves flash protection bits when enabling
quad reads. [XTX flash commands](https://datasheet.lcsc.com/lcsc/2005251035_XTX-XT25F64BWOIGT-S_C558859.pdf#page=14)

Open-drain I²C is available on the second PMOD (J5). SCL is J5 pin 11 (A11)
and SDA is J5 pin 9 (E11), using the Dock schematic's pin numbers. Pull both
lines up to 3.3 V for an attached device.

The standard Sipeed 40-pin module on J3 adds 64 MiB of SDR SDRAM. The two
32 MiB ranks begin at `0x80000000` and `0x82000000`. Both CPU buses can access
the full window through the existing AHB memory endpoint. SpinalHDL's
`BmbSdramCtrl` tracks eight logical banks. The board adapter uses the high
bank bit for chip selection, repeats global commands on each rank, and issues
two x16 BMB transfers per CPU word. SDRAM runs at the selected CPU clock with CAS 3 and
single-halfword SDRAM commands. The inverted forwarded clock gives half a
cycle for command setup and half a cycle for DQ capture. At CAS 3 the chip
launches the first halfword after edge READ+2. An FPGA input register captures
it before edge READ+3. [Package pins](../fpga/tang-primer-25k/pins.cst) ·
[Winbond timing diagram 11.1](https://s3.amazonaws.com/snapeda/datasheet/W9825G6KH-6I_Winbond_Electronics.pdf#page=21)

The Dock UART uses B3 for FPGA RX and C3 for TX. Open its second USB serial
interface at 19200 baud, 8N1, with local echo disabled. The boot ROM identifies
the flash and prints `Flash quad XIP: PASS`. Send `U` at `Send U to load` to
enter the loader. After one second it boots the installed image or stays in
the loader if the image is invalid.

The dedicated board-test XIP application checks all address bits, both rank endpoints, an idle interval
longer than 64 ms, an 8 KiB pattern in each rank, byte and halfword writes,
and instruction fetches from each rank. On success it prints `SDRAM passed: 2 x 32 MiB`.
A data mismatch prints the address and expected and observed values.

The optional Sipeed PMOD-LEDx8 on the first port (J4) uses PIO bits 8–15.
Set the corresponding DIR and DATA bits to light an LED. The board-test application shows
LED mask `0x01` during the test, `0x55` on success and `0x80` on failure.
[Sipeed PMOD pin assignments](https://github.com/sipeed/TangPrimer-25K-example/blob/main/pmod_digitalTube-2bit/src/pmod_digitalTube-2bit.cst)

```sh
make BOARD=tang-primer-25k fpga-plan
make BOARD=tang-primer-25k board-sim
make BOARD=tang-primer-25k J2_ENDIAN=little board-sim
make BOARD=tang-primer-25k fpga
make BOARD=tang-primer-25k fpga-program
make BOARD=tang-primer-25k board-test-app     # build the standalone SDRAM/PMOD payload
make BOARD=tang-primer-25k board-test-upload  # install it in the application partition
make BOARD=tang-primer-25k xip-upload   # press S1 when waiting for the ROM banner
make BOARD=tang-primer-25k isa-hw       # upload, verify and reboot the validation image
```

Set `GOWIN_HOME` to the directory containing `IDE/` and `Programmer/`.
The default is `/home/imi415/Softwares/Tools/Gowin`. Gowin generates the PLL IP
from the board Tcl. The default image is
`build/tang-primer-25k/gowin/j2_tang_primer_25k.fs`. The programming target uses
Gowin Programmer's volatile SRAM operation on the Dock's WINUSB cable. The
simulation runs the production ROM with two flash payloads. The board-test run
checks the PMOD result, both SDRAM ranks and their refresh timing. The ISA run
reads the header through the UART loader, resets with S1, verifies instruction
fetch at the linked application entry and checks the two-cycle AHB error
response at `0x84000000`.

The hardware validation image exercises cache invalidation during instruction
fetch, SDRAM execution and partial stores, APB subword access, CMT, INTC and
the SH-2 ISA regression. At 32 MHz the Dock passed the standalone board test
and the ISA payload in all three execution locations in both byte orders.
Earlier 25 and 32 MHz runs also verified independent boot from flash. A separate run of
the I²C peripheral fixture on J5
verified the five I²C interrupt sources using an unacknowledged address and
the pulled-up data line.

Set `J2_CLOCK_HZ=25000000` for the optional 25 MHz CPU and SDRAM build. The setting
also selects the ROM UART divisor, SDRAM controller timings and simulation PLL.
These commands place the 25 MHz images in their own build directories.

```sh
J2_CLOCK_HZ=25000000 J2_ENDIAN=big python3 tools/fpga.py --board tang-primer-25k --output-dir build/fit25/big build
J2_CLOCK_HZ=25000000 J2_ENDIAN=little python3 tools/fpga.py --board tang-primer-25k --output-dir build/fit25/little build
```

Before the board test moved out of ROM, Gowin 1.9.11.03 Education reported the following results with the full SoC
and default timing-driven placement and routing. The SPI path budgets cover
both FPGA legs of a mode-0 read. The SDRAM pad timing uses the forwarded
clock. The reference-clock timing exception covers the asynchronous presets
of the reset synchronizer. Reports are in `gowin/impl/pnr/` under each build.

| CPU target | Byte order | Routed SoC Fmax | Worst setup | Worst hold | Logic / 23,040 | BSRAM / 56 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 25 MHz | Big | 32.573 MHz | +2.984 ns | +0.190 ns | 11,700 | 37 |
| 25 MHz | Little | 29.591 MHz | +2.883 ns | +0.158 ns | 11,692 | 37 |
| 32 MHz | Big | 32.668 MHz | +0.639 ns | +0.191 ns | 11,765 | 37 |
| 32 MHz | Little | 33.422 MHz | +1.330 ns | +0.183 ns | 11,530 | 37 |

For a destructive write/read test of every 32-bit SDRAM word, select the
full board-test payload. It prints the base of each rank as the sweep starts.
The short and full payloads build under `board-test/` and `board-test-full/`
respectively. Use `isa-upload` to reinstall the ISA application afterwards.

```sh
make BOARD=tang-primer-25k J2_SDRAM_FULL_TEST=1 board-test-upload
```

## ATK-S6-PRO with Xilinx ISE

The 超越者PRO X16 core board uses an XC6SLX16-2FTG256I. The board profile
uses the factory `dfs6lxxx.ucf` and the V1.0 core and base schematics in the
超越者PRO resource disc under `../J2_Ref`. The oscillator, reset, UART and LEDs use LVCMOS33.

| Signal | Package pin | Function |
| --- | --- | --- |
| `sys_clk` | M9 | 50 MHz oscillator, divided to 25 MHz by the PLL |
| `sys_rst_n` | P11 | Active-low reset button |
| `uart_rxd`, `uart_txd` | M12, N11 | CH340 USB serial, 19200 baud |
| `led<0..3>` | R5, M6, M7, T3 | Active-high LED0 through LED3 |

The CPU boots from 32 KiB of on-chip ROM at address zero. It has 8 KiB of
SRAM at `0x8000`, J2 PIO at `0x40000000`, SCIF at `0x40001000`, and CMT at
`0x40003000`. The 256 MiB x16 DDR3 device occupies `0x80000000` through
`0x8fffffff`. ISE Core Generator builds MIG 3.92 for MCB3 using the board's
`mig.prj`. A 32-bit native port serves instruction fetches and data accesses.
The bridge aligns word addresses, applies byte write masks and waits for
calibration before accepting memory requests. PIO input bit 31 reports calibration.

One PLL clocks the DDR3 device at 300 MHz (600 MT/s) and the CPU and
MCB user port at 25 MHz by default. Set `J2_CLOCK_HZ` to the rounded value of
600 MHz divided by an integer to test another CPU clock. Use a separate
`--output-dir` per clock with `tools/fpga.py` to retain the timing reports.

After reset the boot ROM checks calibration, probes each word-address bit
and the final word, verifies byte and halfword strobes, and writes and reads
4 KiB of patterns at the start of DDR3. These probes overwrite their test
locations. The CH340 prints `DDR3 memory test passed` before the LEDs begin
rotating. Board simulation runs this firmware across reset against a native
port model with FIFO backpressure.

```sh
make BOARD=atk-s6-pro board-sim
make BOARD=atk-s6-pro fpga
make BOARD=atk-s6-pro fpga-program
make BOARD=atk-s6-pro J2_ENDIAN=little fpga
make BOARD=atk-s6-pro J2_ENDIAN=little fpga-program
```

`ISE_HOME` can point to the `ISE_DS` directory. Its default is
`ISE/14.7/ISE_DS` alongside the versioned Vivado installation. The build
runs XST, NGDBuild, MAP, PAR, TRACE and BitGen. The routed timing and
utilization reports and `j2_atk_s6_pro.bit` are in `build/atk-s6-pro/ise/`
or `build/little/atk-s6-pro/ise/`. The standard `fpga-plan`, `fpga-rtl`,
`fpga-synth`, `fpga-impl` and `J2_ROM` options also apply.

Volatile programming uses iMPACT to generate SVF, then uses host OpenOCD to
check the FPGA ID, shift the image and confirm DONE. The default cable profile
is Adafruit FT232H (USB `0403:6014`), with D0–D3 wired to TCK, TDI, TDO
and TMS respectively. Set `OPENOCD_INTERFACE` to
an OpenOCD interface script for another cable.

### XC6SLX16 utilization

ISE 14.7 MAP reported the following for the 25 MHz CoreMark performance
images. Each before/after pair embeds the same 300-iteration ROM. The SoC
includes the SH-2 CPU, 32 KiB ROM, 8 KiB SRAM, PIO, SCIF and CMT.

| Resource | Device | Big-endian before DDR | Big-endian with DDR | Little-endian before DDR | Little-endian with DDR |
| --- | ---: | ---: | ---: | ---: | ---: |
| Slice LUTs | 9,112 | 6,558 | 7,248 | 6,565 | 7,233 |
| Slice registers | 18,224 | 4,321 | 4,770 | 4,322 | 4,770 |
| Occupied slices | 2,278 | 2,200 | 2,265 | 2,215 | 2,265 |
| 18 Kbit block RAMs | 32 | 22 | 22 | 22 | 22 |
| DSP48A1 | 32 | 5 | 5 | 5 | 5 |
| PLLs | 2 | 1 | 1 | 1 | 1 |
| MCBs | 2 | 0 | 1 | 0 | 1 |
| Bonded IOBs | 186 | 8 | 57 | 8 | 57 |

The DDR3 PHY uses one BUFPLL_MCB, 22 IODRP2_MCBs, two IODRP2s and 47 OSERDES2s.
Both DDR configurations leave 13 physical slices free at 25 MHz.

### CPU clock sweep on the ATK board

The sweep used a separate ISE 14.7 implementation for each PLL divider on
the XC6SLX16-2. Each DDR-enabled image contains the memory-test ROM compiled
for its CPU clock. The DDR3 clock stayed at 300 MHz throughout. TRACE reported
the following worst CPU setup slack in nanoseconds.

| CPU clock | Big-endian | Little-endian |
| ---: | ---: | ---: |
| 25 MHz | +10.982 | +12.702 |
| 50 MHz | +0.238 | +0.240 |
| 54.545 MHz | +0.231 | +0.263 |
| 60 MHz | −0.087 | −0.613 |
| 66.667 MHz | −1.365 | −2.061 |

Both 54.545 MHz implementations had zero setup and hold errors. Their critical
periods were 18.102 ns (big-endian) and 18.070 ns (little-endian). Both passed
the boot ROM's DDR3 memory test on the physical board at that setting. The next
divider, 60 MHz, produced two failing setup endpoints in big-endian and 25 in
little-endian. The fastest clock verified on this board with these builds was
54.545 MHz. The board profile defaults to 25 MHz.

For comparison, the previous big-endian CoreMark design without the MCB
closed at 50 MHz (+0.248 ns) and missed 54.545 MHz (−1.558 ns). These
were timing-only rebuilds. To reproduce a DDR-enabled sweep point, run:

```sh
J2_ENDIAN=big J2_CLOCK_HZ=54545455 python3 tools/fpga.py --board atk-s6-pro \
    --output-dir build/atk-s6-pro/sweep/be-54545455 build
```

## Ownership

Each board's `build.tcl` sets its build variables and sources its vendor's Tcl
script directly. The launcher runs this entry point under the host's `tclsh` to
identify the tool and generator, then builds the ROM and RTL and starts the
vendor tool. The board Scala SoC configures its CPU, buses, memories, cache and
peripherals. Its `board.h` provides the corresponding software interface to
firmware and host tools. Update both when changing a software-visible address,
clock or interrupt, then run `j2.board.BoardConfigSpec` to check agreement.

A Xilinx board selects its part and constraints before loading the Vivado flow.

```tcl
set generator j2.Generate_Wukong
set top j2_wukong_v1
set board_part xc7a100tfgg676-2
set xdc_file pins.xdc
set jtag_part xc7a100t*
source [file join $::env(J2_FPGA_TOOLS) xilinx.tcl]
fpga_run
```

An Anlogic board supplies its TD project, ADC and SDC template.

```tcl
set generator j2.Generate_TangPrimer
set top j2_tang_primer
set project_file j2_tang_primer.al
set adc_file j2_tang_primer.adc
set sdc_template j2_tang_primer.sdc.in
source [file join $::env(J2_FPGA_TOOLS) anlogic.tcl]
fpga_run
```

On the host, the sourced vendor script reports the launch settings and exits.
In a vendor interpreter, a board can define the following hooks before calling `fpga_run`.

| Hook | Responsibility |
|---|---|
| `board_prepare` | Create/read board IP before elaboration or synthesis |
| `board_post_synth` | Additional constraints and netlist checks |
| `board_pre_impl` | Clock/checkpoint checks before implementation (Xilinx) |
| `board_post_impl` | Board-specific routed-design checks before bitstream generation |

Wukong owns its MIG/reset IP, clock checks, BRAM ownership checks and CDC/skew
constraints in its board directory. These assumptions are not imposed on other
Xilinx boards. The reset qualification scripts also live
there. Tang owns its TD project, pin assignments and timing template.

Generated Tcl exposes `root`, `out`, `board_dir`, `rtl`, `work`, `reports`
and settings from `build/<board>/board.tcl`. Hooks run in the global Tcl context;
procedures should declare the globals they use. Generated files stay under
`build/`; source constraints and project templates are copied, not edited.

## Adding a board

Add the firmware's `board.h`, the vendor Tcl entry point and constraints under
`fpga/<board>/`. Define the hardware parameters in the Scala SoC and register
the board's header and config in `BoardConfigSpec` for validation.

Set `generator` to the Scala `runMain` entry point and `top` to the generated
module name. The vendor flows accept optional repository-relative `rtl_dir`,
`work_dir` and `report_dir` overrides. RTL defaults to `build/<board>/rtl`.
The working directory under `build/<board>/` is `vivado/`, `ise/` or
`anlogic/` according to the vendor flow. Reports default to that directory.

Vivado reads `board_part` and the board-relative `xdc_file`. Set `source_files`
to a Tcl list for designs with multiple RTL files. The default is `<top>.v`.
Set `jtag_part` to select a hardware device by part pattern.

TD reads its device and RTL file list from `project_file`. The launcher stages
that project and `adc_file` and renders `sdc_template` into the working
directory. All three paths are board-relative. Set `jtag_cable` to override
the default cable index of zero.
Anlogic timing templates substitute `@inputClockPeriod@`, `@clockPeriod@` and
board header values. `@if usePll@` / `@endif@` includes the PLL clock when the
Anlogic board enables it. Tang supports clock and PLL diagnostics through
`J2_CLOCK_HZ` and `J2_USE_PLL`. The launcher supplies `J2_ROM_HEX` and
`J2_SPINAL_OUT` to the Scala generator.

Use `make BOARD=<board> fpga-rtl`, `fpga-synth`, `fpga` or `fpga-program` for
the selected FPGA flow. `bootrom` and `xip-app` build firmware under
`build/<board>/rom` and `build/<board>/app-xip`. `board-config` writes clock periods and the flash configuration-slot size to
`build/<board>/board.tcl`. `board-sim` runs the Tang flash/SDRAM simulator,
the Wukong boot simulation, or the Wukong Quad SoC tests. A board can supply
simulation and validation recipes in an optional `fpga/<board>/targets.mk`.

The SoC's ordered `interruptSources` list wires peripheral requests to INTC
inputs. The board header defines their source indices and CPU vector numbers.
Rebuild RTL and firmware after changing the interrupt map. Generic INTC register offsets stay
in `sw/include/j2_intc_regs.h`.

`scifFifoDepth` selects SCIF buffering per board (0–255). Zero retains one holding
register per direction; positive values specify FIFO capacity. All depths use
the SCIF register layout and the same firmware driver. The current boards use
four; changing depth requires regenerating RTL, without a firmware ABI change.
