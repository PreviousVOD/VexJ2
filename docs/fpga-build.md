# FPGA build flows

Select a board for the complete ROM → RTL → synthesis → implementation →
bitstream flow:

```sh
make BOARD=tang-primer fpga TD_HOME=/path/to/TD_4.6.7_Linux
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

## Ownership

Each board's `build.tcl` sets its build variables and sources its vendor's Tcl
script directly. The launcher runs this entry point under the host's `tclsh` to
identify the tool and generator, then builds the ROM and RTL and starts the
vendor tool. `board.properties` supplies the clock, memory map, UART and other
settings shared by RTL and firmware.

Each Scala board SoC directly instantiates its CPU, memories, buses and
peripherals. `scifBase`, `cmtBase`, `spiControlBase` and `xipCacheControlBase`
configure the boot SCIF, CMT, SPI controller and XIP cache control addresses in
both RTL and firmware. Current boards use `0x40001000`, `0x40003000`,
`0x40002000` and `0x40004000`, respectively. `scifFifoDepth=4` selects four-byte
TX/RX FIFOs on both boards. These peripherals occupy aligned 4 KiB windows. Rebuild RTL and
firmware together after relocating them. Memory sizes and windows continue to
come from the board profile, while the board SoC owns the actual memory and
controller choices.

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

Create a directory under `fpga/`, provide its properties, Tcl entry point,
constraints and a Scala top/generator. No board-name registration is needed in
`BoardProfile`, `board_config.py`, the Makefile or the vendor flow.

Set `generator` to the Scala `runMain` entry point and `top` to the generated
module name. Both flows accept optional repository-relative `rtl_dir`,
`work_dir` and `report_dir` overrides. RTL defaults to `build/<board>/rtl`.
The working directory defaults to `build/<board>/vivado` or
`build/<board>/anlogic`, and reports default to the working directory.

Vivado reads `board_part` and the board-relative `xdc_file`. Set `source_files`
to a Tcl list for designs with multiple RTL files. The default is `<top>.v`.
Set `jtag_part` to select a hardware device by part pattern.

TD reads its device and RTL file list from `project_file`. The launcher stages
that project and `adc_file` and renders `sdc_template` into the working
directory. All three paths are board-relative. Set `jtag_cable` to override
the default cable index of zero.
Anlogic timing templates substitute `@inputClockPeriod@`, `@clockPeriod@` and
other property names. `@if usePll@` / `@endif@` conditionally includes PLL timing.

Properties are trusted, version-controlled board descriptions. Shared loaders
check numeric/address invariants, not board names, supported
memory technologies or board-specific PLL combinations. Hardware implementation
constraints belong to the corresponding board components and Tcl hooks.

Environment overrides are opt-in properties: `clockHzEnv=J2_CLOCK_HZ` maps the
named environment variable to `clockHz`. Tang declares its legacy clock/PLL
overrides; Wukong does not, so recursive Make environments cannot change its
clock. The launcher supplies `J2_BOARD_PROPERTIES`, `J2_ROM_HEX` and
`J2_SPINAL_OUT` to the generator. `BoardProfile.load` uses the explicit profile
path when supplied, allowing a new generator or reuse of a compatible top.

Use `make BOARD=<board> fpga-rtl`, `fpga-synth`, `fpga` or `fpga-program` for
the selected FPGA flow. `bootrom` and `xip-app` build firmware under
`build/<board>/rom` and `build/<board>/app-xip`. `board-config` generates the
board configuration files. `board-sim` runs the Tang flash/SDRAM simulator,
the Wukong boot simulation, or the Wukong Quad SoC tests. A board can supply
simulation and validation recipes in an optional `fpga/<board>/targets.mk`.

The board also owns its INTC request map through `interruptSources` (ordered
names). Its SoC wires those names to peripheral requests; the firmware build
emits `j2_board_irqs.h` into its output directory. A board interrupt-map change
requires rebuilding both RTL and firmware. Generic INTC register offsets stay
in `sw/include/j2_intc_regs.h`.

`scifFifoDepth` selects SCIF buffering per board (0–255). Zero retains one holding
register per direction; positive values specify FIFO capacity. All depths use
the SCIF register layout and the same firmware driver. The current boards use
four; changing depth requires regenerating RTL, without a firmware ABI change.
