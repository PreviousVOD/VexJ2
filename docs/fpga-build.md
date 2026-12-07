# FPGA build flows

Select a board for the complete ROM → RTL → synthesis → implementation →
bitstream flow:

```sh
make BOARD=tang-primer fpga TD_HOME=/path/to/TD_4.6.7_Linux
make BOARD=tang-primer-udi fpga      # Tang Primer with the external UDI TAP
make BOARD=wukong-v1 fpga
make BOARD=wukong-v1-quad fpga      # four CPUs, shared DDR/SF3
make BOARD=wukong-v1 fpga-plan       # commands only; no generated files
make BOARD=wukong-v1 fpga-rtl        # ROM and RTL only
make BOARD=wukong-v1 fpga-synth      # Vivado synthesis checkpoint
make BOARD=wukong-v1 fpga-impl       # implement the successful checkpoint
make BOARD=wukong-v1 fpga-program   # volatile JTAG download of the built image
```

`fpga` never programs a device. `fpga-program` uses the default bitstream only
when its implementation completion marker exists. `BITSTREAM=/absolute/path`
selects an explicit image. Neither vendor programming flow writes configuration
flash. Anlogic runs synthesis and implementation together through `fpga`;
`fpga-synth` and `fpga-impl` are Xilinx stages.

`J2_ROM=/path/to/boot.bin` optionally replaces the ROM binary. `TD_BIN` can
select the Anlogic executable directly. `VIVADO_HOME` and `VIVADO_COMPAT_LIB`
select Vivado and its host libraries; `tools/run_vivado.sh` retains the Ubuntu
24 library setup needed by the installed Xilinx tools.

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
