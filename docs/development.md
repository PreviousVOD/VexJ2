# Development and verification

[Project overview](../README.md) · [SoC reference](soc.md)

Run commands from the repository root unless a command changes directories.
Board-specific tool setup and programming are in the [Tang Primer](tang-primer.md)
and [Wukong](wukong-v1.md) guides. Generated RTL, binaries and reports stay under
ignored `build/` directories.

## Toolchain

Run `make toolchain` to populate `tools/local` with sbt 1.10.7, Verilator
5.032 and the SuperH cross-toolchain. The individual targets are
`toolchain-sbt`, `toolchain-verilator` and `toolchain-sh`. Downloads and
build trees are cached under `tools/third_party/`. Scala, simulation and
firmware targets bootstrap their respective tools automatically.

`make toolchain-sh` builds the generic `sh-unknown-elf` sample from
crosstool-NG 1.29.0 with cross-GDB enabled. The release selects GCC 16.2.0
(C and C++), binutils 2.47, GDB 17.2 and Newlib 4.6.0.20260123. The
sample supplies the SuperH multilib selection and defaults to little-endian.
GCC shares compatible runtime libraries between CPU variants. Use
`sh-none-elf-gcc -print-multi-lib` to list the installed variants and
`-print-multi-directory` with CPU and endian flags to see which one is selected.
VexJ2 firmware defaults to `-m2 -mb` for compilation and linking.
`-m2 -ml` selects the little-endian SH-2 runtime. Both `sh-unknown-elf-`
and the project's `sh-none-elf-` prefix are available after sourcing
`tools/env.sh`. [Project defconfig](../tools/third_party/sh-multilib.config) ·
[Upstream sample](https://github.com/crosstool-ng/crosstool-ng/blob/crosstool-ng-1.29.0/samples/sh-unknown-elf/crosstool.config)

Use `J2_ENDIAN=little` on the top-level make command to build matching firmware
and board RTL. The default is `J2_ENDIAN=big`. Little-endian products go under
`build/little/`, with the same subdirectory layout as the default build.
To run the CPU ROM, RTE and interrupt tests on the selectable core, use
`make J2_ENDIAN=little spinal-microcode-verif`. To exercise a board boot, use
`make BOARD=wukong-v1 J2_ENDIAN=little board-sim` or substitute `tang-primer`.
Use the same selection for `bootrom`, `xip-app`, `ase-monitor` and `fpga`.
The board SoCs tie the core input to their configured mode. Custom SoCs can
drive the pin independently on each core. [Reset and bus contract](cpu-architecture.md#bus-contracts)

Before activation the bootstrap links a C++ probe against the target libraries
for each supported CPU and byte order, checks both SH-2 division helpers and
opens the SH-2 binaries in cross-GDB. To repeat the checks, run
`python3 tools/third_party/check-sh-multilib.py tools/local/sh-none-elf`.
On first migration the previous compiler is saved in `tools/local/sh-previous.*`.
Existing callers continue to use `tools/local/sh-none-elf/bin`.

Host prerequisites are Java 21, gcc/g++, make, autoconf, m4, perl, python3,
curl, wget, and Verilator's documented build dependencies. The SH bootstrap
also uses GNU make, makeinfo (texinfo), ncurses development headers, rsync,
flock, host Python development files for GDB, and the standard GNU archive
tools. It builds GNU awk and libtool locally if missing. Verilator is pinned
to 5.032 for compatibility with SpinalHDL 1.14.2. Scalafmt 3.8.4 is
available through sbt. Run `scalafmtAll` in `spinal/` after Scala edits. The
optional VHDL reference build can install GHDL with
`tools/third_party/build-tools.sh ghdl`.

Tang Dynasty 4.6.7 is a separate vendor installation. Set `TD_HOME` or `TD_BIN`,
or put `td` on `PATH`; no vendor installation path is stored in the project.

The Wukong flow uses Vivado through `tools/run_vivado.sh`; see its
[build instructions](wukong-v1.md#build-and-validation) for the required host-library setup.

## Project layout

- `spinal/src/main/scala/j2/core/`: CPU composition, service types, reusable datapath/pipeline units.
- `spinal/src/main/scala/j2/core/{fetch,decode,execute,regfile,schedule,misc}/`: subsystem plugins.
- `spinal/src/main/scala/j2/core/isa/`: ISA definitions and microcode predecoder.
- `spinal/src/main/scala/j2/core/microcode/`: ROM data, control decoding, sequencing.
- `spinal/src/main/scala/j2/memory/`: vendor-independent memory policy contract and inferred implementation.
- `spinal/src/main/scala/j2/vendor/anlogic/`: EG4 ROM mapping, block-ROM and SDRAM PHY primitives, and pad connections.
- `spinal/src/main/scala/j2/vendor/xilinx/`: Vivado block-memory inference policy and I/O buffers.
- `spinal/src/main/scala/j2/bus/`: generic AHB5/APB IP, standalone system BIU, native AHB memory endpoints and cache.
- `spinal/src/main/scala/j2/periph/`: reusable reset controller, ROM/SRAM, GPIO and SPI/XIP peripherals.
- `spinal/src/main/scala/j2/board/atk-s6-pro/`: ATK SoC, clocks, Spartan-6 reset IP interface and DDR3 integration.
- `spinal/src/main/scala/j2/board/tang-primer/`: Tang Primer SoC, clocks, reset and SDRAM integration for the standard and UDI images.
- `spinal/src/main/scala/j2/board/tang-primer-25k/`: Tang Primer 25K SoC, clocks, reset and Dock SDRAM integration.
- `spinal/src/main/scala/j2/board/wukong-v1/`: Wukong top, clock/reset wrappers, AHB DDR bridge, MIG backend and integration.
- `sw/bootrom/`: common boot ROM, profile-selected flash setup and UART loader for both boards.
- `sw/xipapp/`: XIP application and SDRAM read/write/execute tests.
- `tools/xip_image.py`: shared image packager and Tang Primer UART uploader.

Each board keeps its clock primitives in `J2Clock.scala`. Wukong's
`WukongMig.scala` contains only the MIG interface; its separate SoC and DDR-input
MMCMs belong to the board clock file.
- `tools/check_wukong_boot.py`: Wukong upload and boot validation.
- `third_party/qspiflash/`: flash simulator sources only; upstream RTL is removed.
- `fpga/tang-primer/`: Tang Primer board profile, constraints and Tang Dynasty project.
- `fpga/wukong-v1/`: Wukong board profile, pin constraints and MIG configuration.
- `reference/`: original VHDL/VHM sources for simulator cross-reference.
- `docs/isa/j2_isa.csv`: ISA instruction and micro-step specification.

CPU test harnesses use Wishbone adapters under `spinal/src/test/scala/j2/` for
architectural fault injection and bus stimulus.
Native memory regressions are `J2NativeMemorySpec`, `J2AhbDdrBridgeSpec` and
`J2AhbReadCacheSpec`; see [the memory-path reference](ahb-memory.md).

The canonical microcode source is `spinal/src/main/resources/j2_microcode.hex`,
containing all 256 72-bit entries. `j2_predecode.tsv` is the generated opcode
mapping. Spinal generates the memory initialization files used by both FPGA
flows; `make microcode-mif` remains an optional export for legacy flows.
See [memory inference](memory-inference.md) for the synthesis constraints and
backend selection.

## Verification

The commands below run the shared CPU suite and Tang Primer SoC flows.
Wukong has separate boot, DDR and hardware targets in its [board guide](wukong-v1.md#build-and-validation).

```sh
make spinal-test                  # CPU, matrix, ISA, reset, SPI/cache, timer and DDR bridge tests
make spinal-generate              # shared CPU/components under build/spinal/verilog
make BOARD=tang-primer sim-rtl    # Tang simulation top and CPU, inferred memories
make BOARD=tang-primer fpga-rtl   # Tang FPGA top and CPU, EG4 memory backend
make BOARD=wukong-v1 fpga-rtl     # Wukong FPGA top and CPU, Xilinx memory backend
make spinal-microcode-verif       # full ROM, RTE, and interrupt regressions
make verilog-hw-sim               # native SoC and full legacy CPU test ROM
make BOARD=tang-primer board-sim  # direct XIP and blank-flash UART loader tests
make reference-verif              # full ROM and RTE on the VHDL baseline
make fpga-clock-test              # vendor PLL model; run after FPGA RTL generation
make isa-sim                      # CPU regressions + legacy ROMs + shared ISA app, three boot modes
make isa-hw                       # build/timing/PLL + ISA app upload and fresh FPGA boot
```

`j2.Generate` owns common Spinal settings and standalone CPU/component generation;
it has no board dependencies and does not select FPGA primitives. Each board's
`build.tcl` selects its generator. The two Tang entry points are
`j2.Generate_TangPrimer` and `j2.Generate_TangPrimerUdi`. They share the Tang
SoC and select the memory backend locally.
`j2.Generate_Wukong` always generates the complete DDR3-backed SoC.
DDR BIST logic lives in test sources for native-interface regression coverage.

Each board defines its CPU and SoC parameters in the companion object of its
Scala SoC class. Its firmware includes `fpga/<board>/board.h` directly from C
and assembly. The header defines clocks, UART, flash layout, memory and peripheral
addresses, and interrupt numbers. `BoardFirmwareSpec` compiles assertions against
each header to check these values against the hardware. Cache geometry and core
debug settings live in Scala. The board's `build.tcl` selects its FPGA flow.

`J2_FLASH_MICRON` selects the flash initialization code in the common BootROM.
Each board provides 32 KiB of internal SRAM at `0x00008000`. The firmware uses
`J2_SRAM_BYTES` for boot/application stacks and CoreMark's linker layout.
Sizes must be powers of two, at least 4 KiB, and must not overlap other windows.
FPGA BRAM capacity still limits what can be implemented. The supplied ISA app
uses fixed scratch addresses through `0x0000b000`, so it needs at least 16 KiB;
the legacy ROM regressions retain their original 32 KiB SRAM assumption.
The board wrappers own SDRAM/DDR controllers; each board SoC routes a generic AHB
memory window and the core has no knowledge of physical memory technology.
Run `make BOARD=<board> board-config` to generate `build/<board>/board.tcl`
with the clock periods and configuration-slot size. Both Tang targets support
`J2_CLOCK_HZ` and `J2_USE_PLL`. The UDI target also supports `J2_UDI_IDCODE`.
Both ROMs are built with `make -C sw/bootrom BOARD=<board>` and written to
`build/<board>/rom/`. They share image validation, XIP boot and the UART loader. The ROM initializes
its own data/BSS and uses only internal SRAM for a 256-byte upload buffer. It
validates the header before erasing, checks each programmed payload chunk,
checks the complete payload checksum, and commits the header last. It neither
probes external memory nor copies applications into RAM. Applications own their
startup, including data/BSS initialization and any code relocation. The updated uploader and simulators use `Send image` and
`Received <offset>` acknowledgements on both boards.
Source directories use the board names `tang-primer` and `wukong-v1`; Scala
package identifiers use `tang_primer` and `wukong_v1`.

Both Tang generators accept `--sim` for inferred memories and clock bypass.
`make BOARD=tang-primer-udi board-sim` exercises the external TAP.
`J2_FPGA` is no longer a generator switch. Existing RTL output
directories are preserved; `J2_SPINAL_OUT` overrides the directory for any entry
point (relative paths are resolved from `spinal/` when invoked through Make).
The Verilog simulator Makefile selects the Tang simulation entry point explicitly.

The XIP regression covers reset-button and cold startup from preloaded flash,
plus a cold blank-flash UART upload. All paths print `SDRAM tests passed`,
`Timer tests passed`, and `XIP CPU tests passed`. The timer test covers masking,
vector-`0x40` ISR entry, clearing, and rearming. The CPU ROM also runs without a
reset-button pulse.
The timer test also executes `SLEEP` and returns through the timer ISR. The
shared application in `sw/xipapp/isa.c` and `isa.S` checks same-memory atomics
from SRAM and SDRAM, forwarding and delay slots, MAC saturation, and exception
frames after dependent loads. It prints `ISA regression tests passed` before
the final XIP completion marker. `isa-hw` uses the port set in `J2_UART_DEVICE` at 19,200 baud,
programs volatile FPGA configuration SRAM and replaces the dedicated application
flash image. Set `TD_HOME` or `TD_BIN` as for the existing FPGA targets.
Logs and image/source hashes are recorded under `build/isa-validation/`.
A timeout without expected UART output fails. Integration pitfalls and their
fixes are recorded in [the integration notes](integration.md).

For benchmark builds, duration requirements and result comparisons, see
[CoreMark](coremark.md). Recorded test counts and timing figures in the
architecture and bring-up pages describe the revisions validated there.

Board FPGA builds use `make BOARD=<name> fpga`. Each board owns its Tcl entry
point and sources the common Xilinx or Anlogic workflow; see [FPGA build flows](fpga-build.md).
