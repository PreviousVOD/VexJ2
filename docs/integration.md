# Integration and bring-up checks

[Development](development.md) · [CPU architecture](cpu-architecture.md) · [SoC reference](soc.md)

Use the board-specific SoC and memory backend for FPGA generation. Simulation
uses inferred memories and models; a passing simulation does not establish
clock, reset, memory initialization or pin correctness on hardware.

## Reset, clocks and memories

Reset vectors contain initial PC and SP. BootROM startup copies its data and
zeros BSS before C code; application startup owns its own initialization and
any relocation. BootROM uses internal SRAM and boots XIP images only.

Check the generated ROM contents and synthesis memory report, not just the
source hex file. Boot ROM and microcode have synchronous read latency; their
response metadata must stay aligned with returned data. Vendor mapping is
selected at generation time, outside the core. See [memory backends](memory-inference.md).

ATK uses the Spartan-6 EDK processor reset IP. Wukong uses the Vivado processor
reset IP with MMCM lock and synchronized MIG readiness. Tang Primer, its UDI
variant and Tang Primer 25K use the shared HDL peripheral `j2.periph.J2Reset`.
Each wrapper supplies the reference and SoC clocks, PLL lock and the reset
button converted to active high. The default 8-bit counter holds reset for
255 reference-clock edges at startup.
A button press or loss of lock asserts reset even if the SoC clock stops. Release
takes three SoC clock edges after all requests clear. The EG4 PLL-bypass image
uses the 24 MHz oscillator directly. Check both cold startup and FPGA-only
reconfiguration on hardware. Clock changes also affect UART and peripheral timing.

The Gowin V1.9.11.03 Education and Tang Dynasty 4.6.7 catalogs reviewed for these
boards offer global reset primitives. Neither catalog lists a standalone
processor reset sequencer. On the GW5A-25B, `GSR` takes one active-low input.
The generated `PLL_INIT` drives the PLL reset and supplies its lock indication
to the board. Gowin also illustrates external, per-clock reset synchronizers
in its processor integration guide.
[Gowin Primitives, §8.1](https://cdn.gowinsemi.com.cn/SUG283E.pdf#page=28)
and [Gowin AE250, §7.1](https://cdn.gowinsemi.com.cn/IPUG528-1.1E_Gowin_RiscV_AE250_User_Guide.pdf#page=65).

On the EG4S20, `EG_LOGIC_GSRN` drives the device-wide reset network. Its
`gsrn` and optional `sync_clk` inputs leave PLL qualification and the startup
delay to user logic. TD documents the options in the installed *TD User Guide
V4.6*, chapter 3 and table 5-8. In the supplied `sim/eg/eg_logic_config.v`
model, direct mode released reset, while synchronized mode still held it after
ten rising edges with `gsrn` high. This observation applies to the simulation
model. [EAGLE data sheet, startup sequence](https://www.mikrocontroller.net/attachment/520609/Eagle_DataSheet_V2.8_english.pdf#page=60)

## Fetch, buses and flash

An instruction's PC, delay-slot state, memory response and exception metadata
must advance or stall together. Use the existing CPU regressions for dependent
loads, branches, faults, MUL/MAC and TAS.B; [pipeline contracts](sh2-pipeline.md)
describe the supported behavior. Production buses are AHB5 and APB4. Wishbone
adapters under test sources serve reference regressions only.

The XIP cache sits before the physical SPI endpoint. Flash-control writes
serialize with refills and invalidate cached data. Check direct XIP, warm
restart and UART programming independently; a warm flash may retain quad mode.
Tang uses Winbond initialization, while Wukong's separate SF3 uses Micron
4-4-4 commands. The board profile selects the protocol and physical offset.
On Wukong, the onboard configuration flash is separate from application flash.

## Reproduction and evidence

```sh
make spinal-test
make spinal-microcode-verif
make isa-sim
make BOARD=wukong-v1 board-sim
python3 -m unittest discover -s tools -p 'test_*.py'
```

Build with `make BOARD=<board> fpga`. Use the board programming and validation
commands in [Tang Primer](tang-primer.md) or [Wukong](wukong-v1.md).
Programming FPGA SRAM is volatile; UART application upload changes application
flash. Record the generated image/hash, profile, UART transcript and timing
report together so an old bitstream is not mistaken for the current build.

The boot tests cover preloaded flash, warm protocol recovery and blank-flash
upload. The application owns external-memory, ISA, cache, CMT and INTC tests.
Production BootROM polls the four-byte SCIF RX FIFO; it has no RX ISR or
software ring. [SCIF](scif.md) records register, FIFO, error and hardware
validation. [CoreMark](coremark.md) retains benchmark comparisons and durations.
