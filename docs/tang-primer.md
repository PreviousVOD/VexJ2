# Tang Primer port

[Project overview](../README.md) · [Development](development.md) · [SoC reference](soc.md)

The Tang Primer target uses an Anlogic EG4S20 with a 24 MHz oscillator,
8 MiB SiP SDRAM and a dedicated Winbond application flash. Tang Dynasty
provides synthesis and implementation. Run commands from the repository root
with the [toolchain](development.md#toolchain) installed.

## Board integration

`J2TangPrimerSoc` directly instantiates Tang's CPU, ROM/SRAM, buses, boot SCIF,
CMT, 32-bit GPIO, I²C and cached application SPI flash. SCIF, CMT, SPI control and
cache control addresses come from `scifBase`, `cmtBase`, `spiControlBase` and
`xipCacheControlBase` in the board profile; `scifFifoDepth=4` selects four-byte
TX/RX FIFOs. `J2TangPrimer` supplies pads, clocks/reset and SDRAM. Native simulation
uses the same SoC composition as the FPGA top; see [SoC composition](soc.md#board-owned-composition).

```mermaid
flowchart LR
  CLK[24 MHz input] --> PLL[EG4 PLL and BUFG]
  PLL --> RESET[PLL-lock reset controller<br/>32 MHz SoC clock]
  RESET --> CPU[J2Core]

  CPU -->|AHB5 I-bus: memories only| MATRIX[AHB5 routing matrix]
  CPU -->|AHB5 D-bus: all domains| MATRIX

  MATRIX --> ARB[Independent AHB memory arbiters]
  ARB --> ROM[Internal ROM<br/>32 KiB]
  ARB --> SRAM[Internal SRAM<br/>32 KiB]
  ARB --> CACHE[J2ReadCache<br/>4 KiB, two-way, 32-byte lines]
  CACHE -->|line refill| XIP[J2SpiFlash XIP<br/>Apb4SpiXdrMasterCtrl]
  XIP --> FLASH[Winbond 25Q80<br/>quad-SPI flash]
  ARB --> SDRAM[BmbSdramCtrl<br/>8 MiB SiP SDRAM]

  MATRIX --> BIU[Standalone system BIU]
  BIU --> BRIDGE[AHB5 to APB4 bridge]
  BRIDGE --> PB[APB matrix]
  PB --> GPIO[32-bit GPIO<br/>0x40000000]
  GPIO -->|bits 0–2| LED[Onboard RGB LED]
  PB --> UART[J2SCIF<br/>0x40001000]
  PB -->|flash control| CTRL[J2SpiFlash control<br/>0x40002000]
  PB --> I2C[J2I2C<br/>0x40005000]
  PB --> TIMER[J2CMT<br/>0x40003000]
  PB -->|cache control| CACHE
  CTRL -->|APB| XIP
  CTRL -. invalidate and refill hold .-> CACHE
```

ROM and SRAM describe native Spinal `Mem` with synchronous one-cycle reads.
`Generate_TangPrimer` selects the vendor `Eg4MemoryBackend` policy: boot ROM and
microcode map to `EG_LOGIC_BRAM` in the 32K pool, with MIF files generated from
their initialized contents. SRAM retains TD inference into 9K BRAMs. Simulation
uses native memories. See [memory backends](memory-inference.md).

Use `make BOARD=tang-primer fpga-rtl` for FPGA RTL and `make BOARD=tang-primer sim-rtl` for the
simulation wrapper. Common CPU/component generation remains `make spinal-generate`;
it no longer emits board tops or reads the historical `J2_FPGA` switch.

`J2TangPrimerSoc.config` defines the Tang hardware parameters. The SDRAM controller
and PHY live in `j2.board.tang_primer`. Firmware includes `fpga/tang-primer/board.h`
for clock, UART, flash, interrupts and the SDRAM window. The common BootROM uses
`J2_FLASH_MICRON=0` to select Winbond initialization and uses
the same XIP-only image validator and UART loader are used on Wukong. Uploads
use a 256-byte internal-SRAM buffer, verify the payload, and commit the image
header last. The ROM performs no SDRAM tests or RAM-image copies. Rebuild the ROM/bitstream when using the updated uploader.
The Tang Dynasty project/constraints are under `fpga/tang-primer/`, and packaged
FPGA outputs are under `build/fpga/tang-primer/`.

The SDRAM controller is reached through a native AHB endpoint and its BMB
port; there is no Wishbone stage. Current bus architecture and validation are
recorded in [native AHB memory paths](ahb-memory.md).

## I²C header

Both `tang-primer` and `tang-primer-udi` map `J2I2C` at `J2_I2C_BASE` (`0x40005000`). Use byte accesses through `J2_REG8(J2_I2C_BASE, offset)`. The five interrupt sources TXI, TEI, RXI, NAKI and STPI occupy INTC indices 7–11 and vectors 71–75, in that order. [I²C programming guide](j2_i2c.md)

| Signal | J2 header | Board net | FPGA ball |
|---|---|---|---|
| SCL | Pin 2 | B24_N | A4 |
| SDA | Pin 4 | B24_P | A3 |

Both pads are open-drain LVCMOS33 with weak internal pull-ups. [Board schematic, sheet 2](LicheeTang+RV.pdf)

## Application flash

Winbond XIP uses quad-I/O fast-read opcode `0xeb`: a single-bit instruction,
quad address, an 8-bit mode byte, four dummy clocks, and quad data. The BootROM
sets Winbond's QE status bit at 8 MHz, then switches to 16 MHz for XIP
(32 MHz SoC clock divided by two). Before booting, it compares five cached
32-byte blocks against references read using single SPI at the slower rate.
The shared controller's
[data ordering and registered physical interface](soc.md#spi-xip-and-read-cache)
also apply to this board.

The Winbond 25Q80 uses CS=D3, CLK=H4, IO0=B3, IO1=F4, IO2=F5, and IO3=B1.
IO2/WP# and IO3/HOLD# use the flash chip's internal pull-ups outside quad
transfers. The configuration flash on CSO/CCLK is never targeted.

The 2026-11-21 build passes routed setup (+3.320 ns) and hold (+0.135 ns).
Volatile JTAG validation passes the full ISA application at 32 MHz with
16 MHz XIP, including flash qualification, cache and SDRAM tests. Logs and
a copy of the bitstream and timing reports are under
`build/xip-fast/tang-primer/`.

## GPIO pads

Both Tang Primer targets connect GPIO bits 0, 1 and 2 to the onboard RGB LED
at FPGA balls R3, J14 and P13, respectively. Each channel uses a bidirectional
`EG_PHY_PAD` so firmware can set its direction and read the pad level.
GPIO bits 3–31 are unconnected and always read zero in DATA.

Firmware enables the LED outputs through DIR at `0x40000004` before writing
DATA at `0x40000008`. [J2PIO](pio.md) supplies synchronized pad reads and input
edge interrupts through the board INTC map.

## Clock and FPGA build

The default SoC frequency is 32 MHz using internal VCO feedback,
`feedbackDivider=16`, and `outputDivider=12` (24 MHz × 16 / 12).
Override generation parameters with:

```sh
J2_CLOCK_HZ=32000000 J2_USE_PLL=1 make BOARD=tang-primer fpga
```

`J2_USE_PLL=0 J2_CLOCK_HZ=24000000` selects the 24 MHz input directly for diagnosis.
Rebuild clock-dependent firmware when changing the frequency. UART divisors
and simulation baud timing derive from `J2_CLOCK_HZ`; the FPGA SDC is generated
with the same value.

## Programming and application upload

After building the bitstream with `make BOARD=tang-primer fpga`, export
`J2_UART_DEVICE` with the host serial port connected to the board. Program
volatile FPGA memory and listen at 19,200 baud with these commands.

```sh
make BOARD=tang-primer fpga-program
stty -F "$J2_UART_DEVICE" 19200 raw -echo
cat "$J2_UART_DEVICE"
```

`fpga-program` writes only volatile FPGA configuration SRAM, never external
configuration flash. To upload the application after a fresh boot banner:

```sh
make xip-upload
```

If the ROM is already waiting at `J2 loader`, use:

```sh
tools/xip_image.py upload build/tang-primer/app-xip/flash.bin --no-wait
```

Rebuild applications against the current SCIF register map before upload. An
older UART driver can pass the image checksum but fail after the jump. See
[the integration notes](integration.md) for bring-up checks.

Generated output and logs stay under ignored `build/` directories; Verilog TD
logs are under `build/logs/td_verilog`.

## Validation

`make isa-sim` covers reset, cold startup and blank-flash UART upload, followed
by the application's external-memory, cache, APB4, CMT, INTC and ISA checks.
`make isa-hw` builds, checks timing, programs volatile FPGA SRAM and uploads
the application. See [SCIF](scif.md) for the dedicated FIFO/error tests and
recorded hardware runs at the current four-byte FIFO depth. The [LE fabric qualification](le-bus-plan.md#tang-primer-implementation-results) records the production strap measurements and routed resource comparison.

The `tang-primer-udi` board target exposes TCK, TDI, TDO and TMS on side header
J3 and nTRST on J2. See the FT232H wiring table and build instructions in
[UDI TAP and ASE entry](udi.md#tang-build-and-wiring).
