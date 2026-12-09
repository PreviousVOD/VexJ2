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

All board images include the boot ROM. On reset it verifies the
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
On Wukong these commands use the SF3 application flash. The ATK's 8 KiB SRAM
fits the ISA application's writable data and stack. Use XIP or DDR3 for its code.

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
Gowin generates the PLL IP from the board Tcl. The default image is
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

Use `make BOARD=atk-s6-pro fpga-udi` for the 32 MHz image with Tunneled
Transport. Its bitstream and reports are under `build/atk-s6-pro/udi/ise/`.
[Volatile programming and raw OpenOCD tests](udi.md#udi-over-the-fpga-programming-cable).

The 超越者PRO X16 core board uses an XC6SLX16-2FTG256I. The oscillator, reset,
UART and LEDs use LVCMOS33. [Board pin constraints](../fpga/atk-s6-pro/pins.ucf).

| Signal | Package pin | Function |
| --- | --- | --- |
| `sys_clk` | M9 | 50 MHz oscillator for the clock generator |
| `sys_rst_n` | P11 | Active-low reset button |
| `uart_rxd`, `uart_txd` | M12, N11 | CH340 USB serial, 19200 baud |
| `iic1_scl`, `iic1_sda` | T4, T5 | Onboard IIC1, open-drain with external 4.7 kΩ pull-ups to 3.3 V |
| `led<0..2>` | R5, M6, M7 | Active-high LED0 through LED2 |
| `flash_cs_n`, `flash_clk` | T3, R11 | W25Q128 chip select (also LED3) and SCK |
| `flash_dq<0..3>` | T10, P10, N12, P12 | W25Q128 IO0 through IO3 |

The CPU boots from 32 KiB of on-chip ROM at address zero. It has 8 KiB of
SRAM at `0x8000`, J2 PIO at `0x40000000`, SCIF at `0x40001000`, and CMT at
`0x40003000`. The 256 MiB x16 DDR3 device occupies `0x80000000` through
`0x8fffffff`. ISE Core Generator builds MIG 3.92 for MCB3 using the board's
`mig.prj`. A 32-bit native port serves instruction fetches and data accesses.
The bridge aligns word addresses, applies byte write masks and waits for
calibration before accepting memory requests. PIO input bit 31 reports calibration.

The board maps J2I2C at `0x40005000` (`J2_I2C_BASE`). TXI, TEI, RXI, NAKI
and STPI use INTC sources 7–11 and vectors 71–75. IIC1 is shared by the
24C64 EEPROM (7-bit address `0x50`), the PCF8563 RTC and the audio codec.
[I²C register and transfer guide](j2_i2c.md)

The SoC and MCB native P0 run at **32 MHz** by default. From the 50 MHz
oscillator the MIG PLL produces 625 MHz for the PHY, 78.125 MHz for
calibration and 25 MHz for the fabric clock generator. A `DCM_CLKGEN`
multiplies the fabric reference by 32/25. DDR3 CK runs at **312.5 MHz**
(625 MT/s, 3.2 ns). Xilinx specifies 303 MHz as the DDR3 minimum with this
controller. The lowest in-range PLL setting from this oscillator uses a
25 MHz phase detector and a feedback multiplier of 25.
[Xilinx UG388, Table 1-1](https://docs.amd.com/v/u/en-US/ug388)

ISE builds the SoC reset controller from its installed EDK `proc_sys_reset_v3_00_a`
sources. The button and MIG/DCM lock qualify reset in the SoC clock domain.
The board holds a reset request across a stopped clock until the IP acknowledges
it. DDR calibration gates the MCB port. Run `make BOARD=atk-s6-pro reset-sim`
to exercise the vendor VHDL and Spartan-6 UNISIM model with GHDL.

Set `J2_CLOCK_HZ` to override the CPU and P0 frequency. For 25 MHz the
design uses the MIG output directly. Other settings use a DCM ratio and
must pass routed timing. The DDR3 clock stays at 312.5 MHz. Use a separate
`--output-dir` per clock with `tools/fpga.py` to retain the reports.

Spartan-6 releases CCLK (R11) to the design after configuration. The SPI
controller drives that pad directly. The first 1 MiB of the 16 MiB W25Q128
holds the FPGA configuration. Flash offsets `0x100000–0x1fffff` map to CPU
addresses `0x10000000–0x100fffff`. The ROM checks the image header and checksum
and jumps to the application entry (normally `0x10000020`). The UART loader
can update that 1 MiB application partition. SPI control is at `0x40002000`
and XIP cache control is at `0x40004000`.
[Spartan-6 configuration pins, UG380](https://docs.amd.com/api/khub/documents/~cZEJpQs2FyMldtiTCZfOQ/content#page=41)

The standalone DDR3 test checks calibration, probes each word-address bit
and the final word, verifies byte and halfword strobes, and writes and reads
4 KiB of patterns at the start of DDR3. These probes overwrite their test
locations. The board test then reads one byte at the EEPROM's current address
and checks the receive interrupt in the INTC. The CH340 prints the byte and
`IIC1 EEPROM read passed` before LED0–LED2 begin rotating. Board simulation
boots the packed board test across reset using a flash model, a DDR native port
with FIFO backpressure and an EEPROM model on the IIC1 pins. It also boots the
ISA payload and checks its UART result.

Both 32 MHz images passed the current-address read and RXI check on the physical
24C64. The diagnostic uses CKS=10 (336 peripheral clocks per SCL period,
about 95.2 kHz at 32 MHz).

```sh
make BOARD=atk-s6-pro board-sim
make BOARD=atk-s6-pro board-test-app    # build the DDR3 and IIC1 test payload
make BOARD=atk-s6-pro board-test-upload # install it with the UART loader
make BOARD=atk-s6-pro isa-app           # build the ISA payload
make BOARD=atk-s6-pro fpga
make BOARD=atk-s6-pro fpga-program
make BOARD=atk-s6-pro J2_ENDIAN=little fpga
make BOARD=atk-s6-pro J2_ENDIAN=little fpga-program
```

With `J2_UART_DEVICE` set to the board's CH340, run `make BOARD=atk-s6-pro isa-hw`
to verify the XIP ISA payload after upload and again after JTAG reconfiguration.
Set `ISA_MEMORY=sdram` for DDR3 execution or `J2_ENDIAN=little` for the little-endian image.

`ISE_HOME` can point to the `ISE_DS` directory. Its default is
`ISE/14.7/ISE_DS` alongside the versioned Vivado installation. The build
runs XST, NGDBuild, MAP, PAR, TRACE and BitGen. The routed timing and
utilization reports and `j2_atk_s6_pro.bit` are in `build/atk-s6-pro/ise/`
or `build/little/atk-s6-pro/ise/`. The standard `fpga-plan`, `fpga-rtl`,
`fpga-synth` and `fpga-impl` targets also apply.

Volatile programming uses iMPACT to generate SVF, then uses host OpenOCD to
check the FPGA ID, shift the image and confirm DONE. The default cable profile
is Adafruit FT232H (USB `0403:6014`), with D0–D3 wired to TCK, TDI, TDO
and TMS respectively. Set `OPENOCD_INTERFACE` to
an OpenOCD interface script for another cable.

### XC6SLX16 utilization

ISE 14.7 routed both flash-boot images with IIC1 at the default 32 MHz with zero
setup and hold errors. Each uses 23 of 32 block RAMs, 5 DSP48A1s, one PLL,
one DCM and one MCB. The maximum frequencies below are TRACE estimates
for the implemented SoC clock.

| Image | Slice LUTs / 9,112 | Occupied slices / 2,278 | SoC minimum period | SoC Fmax |
| --- | ---: | ---: | ---: | ---: |
| Big-endian | 8,186 | 2,276 | 29.416 ns | 33.995 MHz |
| Little-endian | 8,242 | 2,272 | 26.748 ns | 37.386 MHz |

ISE 14.7 MAP reported the following for the earlier 25 MHz CoreMark performance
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
54.545 MHz. That sweep predates the 32 MHz flash-boot configuration.

For comparison, the previous big-endian CoreMark design without the MCB
closed at 50 MHz (+0.248 ns) and missed 54.545 MHz (−1.558 ns). These
were timing-only rebuilds. To test the same CPU frequency with the current DDR3 and flash configuration, run:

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
clock or interrupt, then run `j2.board.BoardFirmwareSpec` to check agreement.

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
the software-visible constants in the board's firmware-header test.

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
