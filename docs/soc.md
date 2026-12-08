# SoC architecture and software interface

[Project overview](../README.md) · [CPU architecture](cpu-architecture.md)

Each board has its own SoC definition that instantiates its CPUs, ROM/SRAM, bus fabric, SCIF, CMT
and board peripherals. Physical wrappers supply clocks, reset, pads and
external-memory controllers. Source paths and commands below are relative
to the repository root.

## Board-owned composition

| Layer | Responsibility |
| --- | --- |
| `j2.core` | Reusable processor, private PPB and INTC |
| `j2.board.atk_s6_pro.J2AtkS6ProSoc` | ATK CPU, ROM/SRAM, shared instruction/data BIU, AHB decoder, cached configuration flash, APB peripherals and AHB port for DDR3 |
| `j2.board.tang_primer.J2TangPrimerSoc` | Tang Primer CPU, ROM/SRAM, AHB/APB topology, SCIF/CMT, GPIO, I²C and cached application flash |
| `j2.board.tang_primer_25k.J2TangPrimer25KSoc` | 25K CPU, ROM/SRAM, AHB/APB topology, peripherals, cached onboard flash and the AHB port for the 64 MiB Dock SDRAM |
| `j2.board.wukong_v1.J2WukongSoc` | Wukong CPU, ROM/SRAM, AHB/APB topology, SCIF/CMT, 24 GPIO pads and cached SF3 endpoint |
| `j2.board.wukong_v1_quad.J2WukongQuadSoc` | Four Wukong CPUs, shared memories, per-memory BIUs, APB mailbox/core control and per-core interrupt wiring |
| `J2AtkS6Pro` / `J2TangPrimer` / `J2TangPrimer25K` / `J2Wukong` | Physical pins, clocks/reset, pad primitives and SDRAM/DDR integration |
| `j2.bus` / `j2.periph` | Reusable bus and peripheral IP instantiated by each board |

The diagram shows the Tang Primer and Wukong flash-boot topology. On ATK, one
BIU arbitrates instruction and data accesses ahead of a decoder for ROM, SRAM,
the flash XIP window, APB and the external DDR3 port.

```mermaid
flowchart TB
  subgraph BOARD[Complete board-specific SoC]
    CPU[CPU] -->|External I/D| AHB[Board AHB routing matrix]
    CPU -->|Private I/D| PBIU[Two-input private BIU]
    PBIU --> BR[AHB5 to APB4 bridge] --> PB[Core-private APB4 matrix]
    PB --> INTC[Private INTC]
    PB --> INFO[Private System Info]
    PB --> RAMSEL[ASE RAM port select] --> ARAM[4 KiB APB4 ASE RAM]
    PB --> UREG[Optional UDI mailbox and control]
    TAP[Optional UDI TAP and entry sequencer] -->|12-bit RAM offset| RAMSEL
    TAP -. mailbox .-> UREG
    PB --> UBC[Separate ASE and application UBC banks]
    INTC -. Interrupt request .-> CPU
    AHB --> RB[ROM BIU] --> ROM[Board ROM]
    AHB --> SB[SRAM BIU] --> SRAM[Board SRAM]
    AHB --> BIU[Peripheral BIU and AHB-to-APB bridge]
    BIU --> APB[Board APB matrix]
    APB --> SCIF[Boot SCIF at scifBase]
    APB --> CMT[CMT at cmtBase]
    SCIF -. Board IRQ map .-> INTC
    CMT -. Board IRQ map .-> INTC
    APB --> GPIO[Board GPIO]
    APB --> CTRL[Flash and cache controls]
    AHB --> XB[XIP BIU] --> FLASH[J2CachedSpiFlash]
    AHB --> MB[External-memory BIU]
    CTRL --> FLASH
  end
  MB --> MEM[Board SDRAM or DDR controller]
  GPIO --> PADS[Available board GPIO pads]
  FLASH --> SPI[Board application-flash pins]
```

Each target composes the reusable CPU, bus and peripheral IP in its board package.
`J2TangPrimer25K.config` supplies the 25K clock, RAM sizes, XIP partition,
cache geometry and interrupt order. The Gowin wrapper connects the SoC to
the Dock SDRAM controller and physical pins.

Each flash-boot SoC configures `scifBase`, `cmtBase`, `spiControlBase` and
`xipCacheControlBase`. Current addresses are `0x40001000`, `0x40003000`,
`0x40002000` and `0x40004000`, respectively.
The current peripheral IP uses aligned 4 KiB windows. Overlapping board APB
mappings are rejected, and these control windows cannot overlap private PPB. Each board's
BIU window encloses its APB targets; unmapped addresses return bus errors.

Each flash-boot board's `board.h` defines the corresponding `J2_SCIF_BASE`, `J2_CMT_BASE`,
`J2_SPI_CONTROL_BASE` and `J2_XIP_CACHE_CONTROL_BASE` macros for C and assembly.
Peripheral register macros use `J2_<MODULE>_*`. For example, the `J2I2C`, `J2CMT`
and `J2SCIF` modules use `J2_I2C_*`, `J2_CMT_*` and `J2_SCIF_*`.
Register offsets, masks and register macros live in `sw/include/j2_<module>_regs.h`.
Drivers with callable APIs also provide `j2_<module>.h`, which includes the register header.
For example, `j2_intc.h` exposes the interrupt controller functions and `j2_intc_regs.h` defines its registers.
Rebuild RTL and firmware after changing an address. `BoardConfigSpec` checks the
header against the Scala config used for elaboration.

Each board's `interruptSources` sequence lists the source names in INTC index
order. Its SoC connects the peripheral requests and sizes the CPU's private INTC
for those sources.

The single-core profiles start with `CMT0,CMT1,SCIF_ERI,SCIF_RXI,SCIF_TXI,SCIF_BRI,PIO` (sources
0–6, vectors 64–70). Tang Primer, Tang Primer 25K and ATK-S6-Pro assign I2C_TXI, I2C_TEI, I2C_RXI, I2C_NAKI and I2C_STPI to sources 7–11 (vectors 71–75). C and assembly include the selected board’s `board.h` for IRQ and vector constants.
BootROM, application and CoreMark vector tables use those definitions, while
`j2_intc_regs.h` contains only the reusable controller's register definitions.
Quad Wukong adds `IPC`; shared peripheral requests reach every private INTC,
while each core receives only its own mailbox bank's IPC request.
Rebuild RTL and firmware together after changing the board's interrupt map.
Adding a peripheral means defining its physical request connection in that
board’s SoC and adding the matching IRQ and vector constants to its header.
FPGA generation and simulation instantiate the same board-specific SoC.

## Bus matrix

`Ahb5RoutingMatrix` connects the 32-bit CPU instruction and data ports.
Both CPU modes use LE physical byte lanes throughout the matrix. Single-core targets use HMASTER values 0 and 1; quad Wukong uses eight
ports, with I/D IDs `2 * core` and `2 * core + 1`. Both use SINGLE transfers and separate
address/data phases. The I-bus reaches ROM, SRAM, XIP and external memory; the
D-bus additionally reaches the peripheral domain. Unmapped or forbidden
accesses return the standard two-cycle AHB ERROR response.

Before reaching this shared matrix, both CPU ports route `0xe0000000–0xefffffff`
to the core-private PPB. That entire range is executable and non-cacheable;
a two-input private BIU sequences the owning CPU’s fetch and data requests
through one LE AHB5-to-APB4 bridge into the PPB matrix. In UDI builds the
debug port joins at the ASE RAM leaf.

ROM, SRAM, XIP and external memory remain on AHB5, each behind an independent
`J2Biu`. The routing matrix exposes decoded ports; these standalone BIUs
are instantiated explicitly in each board SoC. Each contains one generic
`Ahb5SubordinateArbiter`, so arbitration is not duplicated.

A standalone **`J2Biu`**, outside the generic AMBA library, covers the peripheral
domain covering its board's APB mappings (`0x40000000`–`0x40005fff` on Tang). It precedes `Ahb5ToApb4Bridge` and `Apb4Matrix`,
which selects GPIO, SCIF, SPI control, CMT, cache control and board-specific peripherals. The BIU composes
standard AHB arbitration and persistent lock ownership at that system boundary;
programmable access-control policy is not implemented yet. Destination ownership
uses the physical ingress port. HMASTER reaches the bridge unchanged; APB4 has
no master-ID or lock signals. See [APB and BIU architecture](apb.md).

TAS holds HMASTLOCK across its read/modify/write sequence, including idle gaps.
The instruction port defers prefetch while the data port holds a reservation.
The sequencer can finish TAS without that prefetch, releases the reservation
on write completion (or error), then waits for fetch before starting the next
instruction. No instruction port borrows another port's reservation.

HPROT marks privileged, non-bufferable accesses, distinguishing instruction
from data. Memory accesses are cacheable; the external IP aperture
`0x40000000–0x4fffffff` and private PPB `0xe0000000–0xefffffff`
are non-cacheable for instruction and data accesses. The matrix transports attributes without applying a security
policy. See the [generic AHB5 library](ahb5.md) for protocol and identity rules.

CPU and board memory ports use native AHB5. ROM, SRAM and the XIP cache accept AHB
through `J2AhbMemoryEndpoint`; Tang SDRAM feeds the SDRAM controller's BMB port
directly, and Wukong DDR feeds the MIG request/response mailboxes directly.
GPIO, SCIF, CMT, SPI control and cache control expose native APB4 interfaces.
There is no Wishbone interface or conversion anywhere in the production SoC.
See [native AHB memory paths](ahb-memory.md) for phase timing and backend contracts.

Board peripheral registers support naturally aligned byte, halfword and word AHB
accesses. The bridge aligns the APB address and generates `PSTRB` for writes;
the CPU selects read lanes from the returned word. Both CPU modes use little-endian register lanes. The low byte and the low
halfword of a 32-bit register start at its base address. CMT packs 16-bit registers. SCIF byte and halfword
registers occupy separate APB words; reading SCFRDR pops one received byte. SPI command writes
require their complete payload lanes; see the [APB4 contract](apb.md).

The flash image format is unchanged. Peripheral bases use the relocated map
below; CMT and SCIF register interfaces replace the previous timer and UART maps.
Rebuild firmware for these interfaces; old application binaries are incompatible.

## Memory map

These are the board profiles' current mappings. `J2SocConfig` configures the XIP
base, range and physical flash offset, external-memory range, clock and UART.
The board selects its external-memory window.

| Region | Address range |
|---|---:|
| Internal ROM | `0x00000000`–`0x00007fff` |
| Internal SRAM | `0x00008000`–`0x00008000 + sramBytes - 1` (default end `0x0000ffff`) |
| SPI flash XIP, 1 MiB | `0x10000000`–`0x100fffff` |
| Tang Primer SiP SDRAM, 8 MiB | `0x80000000`–`0x807fffff` |
| Tang Primer 25K Dock SDRAM, 64 MiB | `0x80000000`–`0x83ffffff` |
| Wukong DDR3, 256 MiB | `0x80000000`–`0x8fffffff` |
| GPIO | `0x40000000` |
| Boot SCIF | `scifBase` (currently `0x40001000`) |
| SPI flash control | `spiControlBase` (currently `0x40002000`) |
| CMT | `cmtBase` (currently `0x40003000`) |
| XIP cache control | `xipCacheControlBase` (currently `0x40004000`) |
| Tang I²C | `0x40005000` |
| Quad IPC mailbox | `0x40008000` |
| Quad core reset/vector control | `0x40009000` |
| Private System Info | `0xe0000000` (256-byte block) |
| Optional UDI control/mailbox | `0xe0000100` (256-byte block) |
| Private INTC | `0xe0000900` (512-byte block) |
| ASE break controller | `0xe0000200` (256-byte block) |
| Application UBC | `0xe0000300` (256-byte block) |
| Private ASE RAM | `0xe0010000`–`0xe0010fff` |

Shared IP uses 4 KiB windows within `0x40000000–0x4fffffff`; board validation
rejects control windows outside that region or overlapping GPIO/another control.
The private PPB aperture is `0xe0000000–0xefffffff`, decoded independently by
each core for instruction and data accesses. The entire range is executable and
non-cacheable; both CPU ports share the private fabric, while unmapped addresses
still fault locally. ASE RAM is an APB4 slave within this range. There are no compatibility aliases at the former `0xff00xxxx` or
`0xffffexxx` addresses. Firmware and FPGA images must be rebuilt together.

PPB offset `0x100` contains [UDI control/mailbox registers](udi.md) when
`udiEnabled` is set; it faults as unmapped otherwise.
The [ASE and application UBC banks](ubc.md) at offsets `0x200` and `0x300` have
independent registers and match flags. Their comparator notifications are not yet
connected to precise monitor entry or user-break exception delivery.

ROM and SRAM describe native Spinal `Mem` with synchronous one-cycle reads.
Board generation selects [memory backends](memory-inference.md) independently
of the core and SoC; the address map and storage sizes are unchanged.

## SPI XIP and read cache

`J2CachedSpiFlash` composes the generic read cache with `J2SpiFlash`, keeping
SPI offset translation, refill hold and invalidation together. Each board
instantiates this reusable endpoint and maps its two APB control ports.
`J2SpiFlash` wraps native `Apb4SpiXdrMasterCtrl`. Responses are assembled in
little-endian bus order and aligned to 32-bit words before the CPU selects a byte
or halfword lane. The physical `toSpi()` adapter registers outputs and inputs
to match the controller's receive pipeline; the raw XDR interface must not
drive pins directly. Board-specific flash setup covers
[Tang Primer's Winbond device](tang-primer.md#application-flash),
[the 25K shared configuration flash](fpga-build.md#tang-primer-25k-with-gowin) and
[Wukong's SF3](wukong-v1.md#integration-boundary).

The shared XIP read cache defaults to 4 KiB, 32-byte lines and two ways (64 sets).
Set `xipCacheBytes`, `xipCacheLineBytes` and `xipCacheWays` in the board’s Scala SoC config.
The reusable `J2ReadCache` module sits between the XIP AHB arbiter and
the SPI controller, using a generic word-burst refill interface.
`J2ReadCacheConfig` sets capacity, line size, way count, base address and mapped range; the
board uses its profile's XIP base/range for both the AHB mapping and cache configuration. Misses refill a
complete line in one quad-SPI transaction; hits serve both instruction and data
reads from synchronous RAM. Reset and accepted
flash-control writes invalidate all lines. Control accesses wait for an active
refill and CS release. Writing `1` to `xipCacheControlBase` explicitly invalidates all
ways; reads return busy in bit 1 and zero in other bits. See the
[cache architecture and validation](cache.md).

## Application image and boot modes

`tools/xip_image.py pack` prefixes each application with a 32-byte big-endian
header. All reserved words must be zero.

| Offset | Field | Meaning |
|---:|---|---|
| `0x00` | Magic | `J2X1` (`0x4a325831`) |
| `0x04` | Entry address | Halfword-aligned address inside the application |
| `0x08` | Application length | Payload bytes, excluding the header |
| `0x0c` | Checksum | Sum of all payload bytes, modulo 32 bits |
| `0x10` | Load address | Must equal the XIP payload address (`0x10000020`) |
| `0x14`–`0x1f` | Reserved | Three zero words |

The boot ROM validates the header and checksum and jumps into flash. The ISA
payload built with `ISA_MEMORY=xip` executes there directly. With
`ISA_MEMORY=sram` or `sdram`, a flash-resident stub copies the linked code
and vectors to RAM and jumps to their new address. Application startup then
initializes writable data and installs VBR. All three payloads use the same
ROM and header format.

The flash-boot boards use the same ROM and UART protocol. Uploads use a 256-byte buffer
in internal SRAM: validate the header, erase affected sectors, program and
verify payload chunks, check the checksum, and commit the header last. The
`Received <offset>` response acknowledges each programmed chunk. See the
[loader guide](wukong-v1.md#application-upload).

ROM and application startup copy `.data` from their image to internal SRAM and
clear `.bss` before entering C. CoreMark already follows this convention.
`make BOARD=wukong-v1 xip-app` builds the XIP ISA application with the board profile's clock
and SRAM settings. External-memory tests remain in the application.

## 32-bit GPIO

`J2PIO` uses APB4 at `0x40000000`, with 32 logical pins and one aggregated
interrupt. All registers are 32-bit and reset to zero.

| Offset | Register | Function |
|---:|---|---|
| `0x00` | CR | Bit 0 IE enables interrupt delivery |
| `0x04` | DIR | Per pin: 0 input, 1 output |
| `0x08` | DATA | Read synchronized pin inputs; write output-configured pins only |
| `0x0c` | ISR | Sticky per-pin pending flags, W1C |
| `0x10` | ICR0 | Two-bit modes for pins 0–15 |
| `0x14` | ICR1 | Two-bit modes for pins 16–31 |

Modes are 00 disabled, 01 rising, 10 falling and 11 reserved/disabled.
Input-only edge detection continues while IE is zero. IE, DIR and ICR gate the
registered aggregate request; changing them does not clear pending flags.
New edges win over simultaneous W1C. See [PIO](pio.md) for synchronization,
byte strobes and firmware migration.

Tang Primer and its UDI variant use bits 0–2 for the RGB LED. Their DATA bits
3–31 read zero. Tang Primer 25K reads S2 on bit 0 and drives the J4 PMOD-LEDx8
from bits 8–15.
Wukong exposes 24 pads corresponding to software
bits 0–15 and 24–31; inputs 16–23 read zero and their output registers cannot
drive the J11 flash pins. Software numbering and register behavior are preserved.
Pad primitives and pin assignments are board-specific; see
[Tang Primer GPIO](tang-primer.md#gpio-pads) and
[Wukong board wiring](wukong-v1.md#board-profile).

## Compare match timer

`J2CMT` implements two 16-bit SH7124/SH7125 CMT channels at the board's
`cmtBase` address (currently `0x40003000`). APB PCLK is Pφ; each channel selects PCLK/8, /32,
/128 or /512. There is no separate timer clock source or fixed 1 MHz tick.
See [CMT behavior and software migration](cmt.md).

| Offset | Register | Reset |
|---:|---|---:|
| `0x00` | CMSTR: STR0/STR1 start bits | `0x0000` |
| `0x02` | CMCSR0: CMF[7], CMIE[6], CKS[1:0] | `0x0000` |
| `0x04` | CMCNT0 | `0x0000` |
| `0x06` | CMCOR0 | `0xffff` |
| `0x08` | CMCSR1 | `0x0000` |
| `0x0a` | CMCNT1 | `0x0000` |
| `0x0c` | CMCOR1 | `0xffff` |

Registers are halfwords, packed into LE APB words. Byte and halfword writes
preserve adjacent fields; aligned longword accesses cover both halfwords.
CMF is sticky W0C: write zero to clear, one to preserve; reads have no side effects.
On a match, the counter clears and resumes periodic counting, with period
`(CMCOR + 1) * divisor` PCLK cycles. Equality can also set CMF while stopped.

The two interrupt outputs are registered `CMIE && CMF` levels, wired to private
board-mapped INTC sources (currently 0/1, vectors 64/65). Firmware programs their priorities and enable
bits; both reset disabled. The validation application and CoreMark use priority
14 for CMT0.

## Serial interface

`J2SCIF` at the board's `scifBase` (currently `0x40001000`) always uses the SH7265 SCIF register layout.
`scifFifoDepth` selects per-direction buffering: zero keeps one holding register;
positive values specify 1–255 FIFO entries. Both board defaults are four.
It supports asynchronous 7/8-bit UART framing, parity, stop bits, errors and four
registered interrupt sources. Unsupported mode bits are hard-wired. The shared
application driver polls TDFE and the receive count; BootROM polls the hardware
RX FIFO with errors latched until retry, without an RX ISR or software ring. ERI/RXI/TXI/BRI connect through the board interrupt map, currently sources
2–5 (vectors 66–69), independently enabled and prioritized. See the
[SCIF register and timing reference](scif.md).

## Board integration validation

`BoardSocSpec` runs both actual SoCs with default profiles and configurations
that relocate SCIF/CMT/SPI/cache control, enlarge SRAM and reorder interrupt
sources. Firmware exercises UART reception, CMT0 and INTC priority/pending
behavior over multiple reset seeds. BootROM polling and optional ISR receive
paths also have dedicated simulations. The board boot tests run the shared
XIP application, including external-memory, ISA and peripheral checks.
See [SCIF](scif.md) for current boot/upload and physical-board evidence.
