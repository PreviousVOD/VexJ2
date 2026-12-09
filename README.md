# J2 / SH-2 processor and SpinalHDL SoC

This project implements a pipelined SH-2 processor and a complete FPGA SoC in
SpinalHDL, derived from the J-Core J2 design. Scala generates the CPU, bus
matrix, peripherals and board tops. Original J-Core VHDL is retained for
simulator cross-reference.

## ISA and pipeline

The architectural baseline is the [Renesas SH-2 processor manual](docs/isa/REN_rej09b0171_superh_MAH_20040630.pdf).
The core targets standard SH-2 behavior: J2-only `SHAD`, `SHLD`, `CAS.L` and
`BGND` encodings raise illegal-instruction exceptions; SH-2 `TAS.B` remains
supported. J2 names remain in source and module interfaces.

The pipeline follows IF / ID / EX / MA / WB responsibilities. A hybrid decoder
issues an instruction's first operation directly and uses synchronous microcode
for continuation and system operations. Fetch retains the unused halfword of
an aligned 32-bit instruction word. Registered MUL/MAC arithmetic progresses
independently of stalled CPU slots. The implementation is not a cycle-exact
Renesas SH-2 model.

CPU components and pipeline-stage packages live under `j2.core`. The CPU is
composed from SpinalHDL FiberPlugins. Each subsystem owns its state
and exposes typed services; explicit pipeline payloads carry control, data and
instruction metadata together through stalls and faults.

## SoC organization

Separate AHB5 instruction and data buses connect through a routing matrix.
Memory domains use independent arbiters. A standalone system BIU precedes the
AHB-to-APB bridge and peripheral matrix; it is separate from the AMBA library.
A shared, configurable set-associative read cache serves the SPI XIP region.
The SoC includes boot ROM, SRAM, SCIF UART, GPIO and CMT timers; board wrappers supply
external memory, clocks, reset and pins.

```mermaid
flowchart LR
  CPU["SH-2 CPU<br/>FiberPlugins / hybrid decode"] --> BUS["AHB5 routing matrix"]
  CPU --> PPB["Core-private BIU, AHB5 to APB4 bridge and PPB matrix"]
  PPB --> ASE["ASE RAM"]
  PPB --> REG["INTC / System Info / UBC banks / optional UDI registers"]
  UDI["Optional UDI TAP"] -->|RAM-local port| ASE
  BUS --> ARB["Independent AHB memory arbiters"]
  ARB --> MEM["Boot ROM / SRAM"]
  ARB --> CACHE["XIP read cache"]
  CACHE --> SPI["SPI application flash"]
  ARB --> EXT["Board external memory"]
  BUS --> BIU["Standalone system BIU"]
  BIU --> BRIDGE["AHB5 to APB4"]
  BRIDGE --> APB["APB matrix"]
  APB --> IO["SCIF UART / GPIO / CMT<br/>SPI and cache control"]
```

Applications execute from cached SPI flash and can relocate their own code into RAM.
A resident ROM validates application images and provides a UART loader.
Board-specific SoCs support Tang Primer / Anlogic EG4S20 with SiP SDRAM and
Wukong v1 / Xilinx XC7A100T with DDR3 and Pmod SF3 application flash.
The Tang Primer 25K runs its own single-core SoC on the Gowin GW5A-25B, with 64 MiB of external SDRAM and cached XIP from offset 1 MiB of the onboard flash. [Tang Primer 25K board guide](docs/fpga-build.md#tang-primer-25k-with-gowin)
The ATK 超越者PRO X16 board builds with [Xilinx ISE 14.7 using `BOARD=atk-s6-pro`](docs/fpga-build.md#atk-s6-pro-with-xilinx-ise).

## Documentation

| Topic | Guide |
|---|---|
| CPU ownership, services and timing contracts | [CPU architecture](docs/cpu-architecture.md) |
| SH-2 stages, instruction issue, MUL/MAC and fetch | [SH-2 pipeline](docs/sh2-pipeline.md) |
| SH-2 manual review, open findings and instruction coverage | [SH-2 core review](docs/isa/sh2-core-review.md) |
| Bus matrix, memory map, cache, boot images and registers | [SoC reference](docs/soc.md) |
| Cache geometry, refill and invalidation | [Read cache](docs/cache.md) |
| Generic AHB5 interfaces, interconnects and arbiters | [AHB5 IP library](docs/ahb5.md) |
| APB peripherals, bridge and standalone BIU | [APB subsystem](docs/apb.md) |
| SH7265-style SCIF and SH7124/SH7125-style CMT | [SCIF](docs/scif.md) · [CMT](docs/cmt.md) |
| Reusable SH7216-style I²C controller and target peripheral | [J2I2C](docs/j2_i2c.md) |
| GPIO direction, data and edge interrupts | [PIO](docs/pio.md) |
| Core-private PPB and NVIC-style INTC | [PPB / INTC reference](docs/ppb-intc.md) |
| UDI TAP, ASE vectors and Tang debug wiring | [UDI / ASE](docs/udi.md) |
| Toolchain, source layout and verification commands | [Development](docs/development.md) |
| Tang Primer clocks, pins, build and programming | [Tang Primer](docs/tang-primer.md) |
| Wukong clocks, SF3, DDR3, build and programming | [Wukong v1](docs/wukong-v1.md) |
| Benchmark procedure, comparisons and recorded results | [CoreMark](docs/coremark.md) |
| Bring-up failures and fixes | [Integration notes](docs/integration.md) |
