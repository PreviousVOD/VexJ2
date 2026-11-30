# Native AHB memory paths

Production CPU ports and board memory interfaces use the SH-2 AHB5 profile.
APB4 serves peripheral registers and each core’s private ASE RAM. Wishbone exists only in historical verification fixtures
under `spinal/src/test/scala`; it is absent from production RTL.

```mermaid
flowchart LR
  CPU[CPU instruction/data AHB5] --> MATRIX[AHB5 routing matrix]
  CPU --> PPB[Private BIU, AHB5 to APB4 bridge and PPB matrix] --> ASE[4 KiB APB4 ASE RAM]
  MATRIX --> ROMBIU[ROM BIU] --> ROM[Boot ROM]
  MATRIX --> SRAMBIU[SRAM BIU] --> SRAM[SRAM]
  MATRIX --> XIPBIU[XIP BIU] --> CACHE[Shared XIP cache]
  CACHE --> SPI[Native line refill / SPI controller]
  MATRIX --> MEMBIU[External-memory BIU]
  MEMBIU --> MEM[AHB SDRAM / DDR endpoint]
  MEM --> PHY[Board memory controller / PHY]
  MATRIX --> BIU[Peripheral BIU]
  BIU --> APB[AHB-to-APB4 bridge / APB matrix]
```

## Address and data phases

`J2AhbMemoryEndpoint` owns one accepted AHB data phase at a time. It samples
address/control only on HSEL, HREADY and NONSEQ/SEQ. It captures HWDATA on the
following cycle, then presents a stable internal command until the memory
engine accepts it. `J2MemoryPort` is a pair of internal ready/valid streams,
not another external bus or a Wishbone compatibility interface.

The endpoint buffers the result before completing AHB. Backend errors and
illegal transfer sizes/alignment produce HRESP=ERROR for one HREADYOUT=0 cycle,
followed by HREADYOUT=1. The final response cycle can accept a new address.
IDLE/BUSY never issue memory commands. Changing the next address, HSEL or
HTRANS cannot cancel an already accepted operation. Common reset discards
pending state and must reset the attached memory controller too.

HSIZE supports byte, naturally aligned halfword and naturally aligned word
accesses. Both CPU byte orders map offset zero to physical lane 0. ROM writes remain acknowledged
and ignored, preserving prior behavior; XIP-cache writes return ERROR.
Locks and HMASTER ownership remain in the destination arbiter, including TAS
gaps. Memory leaves neither release nor reinterpret those reservations.

## Memory engines

- ROM/SRAM retain their 32 KiB sizes, synchronous reads and generic block-memory
  implementation policies. SRAM writes happen only on command acceptance;
  stalls cannot repeat a write. Four byte banks preserve LE lane selection.
- Each core also has 4 KiB of APB4 ASE RAM at `0xe0010000`. Its private APB4
  matrix decodes the complete window before address narrowing. Both CPU ports
  can access the four byte banks. Reset preserves the stored bytes.
  See [ASE memory and UBC](ubc.md) for its reset and access contract.
- The cache has configurable capacity, line size and way count, synchronous arrays,
  full-line publication and APB invalidate register. An accepted request stays
  pending through invalidation/refill retries. Short, long or errored refills
  are drained and rejected without publishing a valid line.
- Tang's endpoint emits one aligned, four-byte BMB operation with byte masks
  directly to `BmbSdramCtrl`. BMB response completion/error becomes the AHB
  result; `WishboneToBmb` is no longer instantiated.
- Wukong's endpoint sends captured address/data/mask/direction through the
  existing toggle mailboxes. Both the DDR bridge and `J2MigBackend` live in
  `j2.board.wukong_v1`; Tang's SDRAM controller lives in `j2.board.tang_primer`.
  The common SoC exposes only an AHB memory port. `J2MigBackend` keeps the tested 16-byte burst
  packing, native byte masks, write-data-before-command ordering, timeout poisoning
  and coordinated-reset behavior. The mailboxes are at
  `bridge/{requests,responses}`; CDC constraints also recognize the historical
  wrapped hierarchy when analyzing old checkpoints.

The memory frontend follows the supplied Arm IHI0033C address/data phase and
two-cycle ERROR rules. It is a blocking subordinate; this change does not add
pipelined outstanding memory operations or DDR burst aggregation.

## Verification

`J2NativeMemorySpec` exercises HREADY/HSEL gating, IDLE/BUSY, back-to-back
address/data phases, LE lanes, malformed accesses and every ROM word.
`J2AhbDdrBridgeSpec` uses independent bus/UI clocks and randomized MIG stalls,
checking all legal lane masks and burst slots, bounds, locks, late replies,
timeout/calibration poisoning and reset with traffic in flight.
`J2AhbReadCacheSpec` covers three cache/window geometries, the 2^32 boundary,
refill stalls/errors/lengths, LRU, APB invalidation and refill hold.

The complete boot/ISA applications exercise SDRAM/DDR execution, byte lanes,
stack accesses, TAS and exception behavior through the production fabric.

Validation on 2026-11-19, after baseline commit `42a7ec6`:

| Check | Result |
|---|---|
| Shared suite | 82 tests passed, including six new native-AHB memory/cache/DDR cases |
| Tang SoC simulation | Reset, cold boot and UART loader passed the complete ISA/pipeline application |
| Wukong SoC simulation | XIP, DDR, XIP upload/recovery, DDR upload and bad-checksum scenarios passed |
| Tang FPGA, 32 MHz | Setup slack +5.979 ns; hold slack +0.135 ns; 51 × 9K and 10 × 32K BRAM |
| Wukong FPGA, 72 MHz | Setup slack +0.488 ns; hold slack +0.039 ns; 17 RAMB36 and 4 RAMB18; CDC, skew and DRC passed |
| Tang hardware | Application upload and independent reboot passed every ISA/pipeline marker |
| Wukong hardware | DDR and XIP application upload/boot all passed every ISA/pipeline marker |

`build/native-ahb-validation/` holds the source snapshot, generated RTL, FPGA
images, timing/CDC reports, simulator logs and hardware UART transcripts.
`production-bus-check.json` records that both generated SoCs and production
Scala contain no Wishbone interfaces. FPGA programming was volatile; application
flash validation used the existing test images.

## Per-memory BIU composition

Baseline: `542f6e5` (common core reset plugin and shared interrupt routing).

Every bus-visible memory has its own standalone `J2Biu`, connected
directly to its destination on `Ahb5RoutingMatrix`. Board-owned SoCs instantiate
the BIUs and memory endpoints. The matrix remains the generic AMBA routing
component; each BIU owns arbitration and lock retention for one destination.

The matrix decodes these four memories independently:

| Destination | Tang / single Wukong before | Quad Wukong before | Current on all targets |
|---|---|---|---|
| Boot ROM | AHB arbiter | AHB arbiter | Dedicated ROM BIU |
| SRAM | AHB arbiter | BIU | Dedicated SRAM BIU |
| Cached SPI XIP | AHB arbiter | AHB arbiter | Dedicated XIP BIU |
| SDRAM / DDR3 | AHB arbiter | BIU | Dedicated external-memory BIU |



This produces four memory BIUs plus the existing peripheral BIU per board.
Each memory BIU receives the matrix's per-manager destination ports and emits
one AHB subordinate connection. The XIP BIU sits before the cache so cache hits
and misses share the same arbitration boundary. External-memory BIUs remain
in the SoC clock/reset domain, before the board's memory endpoint and any CDC.

`J2Biu` currently wraps exactly one `Ahb5SubordinateArbiter`. Replacing the plain
arbiters standardizes ownership without introducing a second
arbitration stage or additional protocol latency. This change is not expected
to improve throughput by itself. Implementation timing must still be measured
because hierarchy changes can affect synthesis and placement.

The board SoCs instantiate `romBiu`, `sramBiu`, `xipBiu` and
`externalMemoryBiu`. Every BIU has two manager inputs on the single-core targets
and eight on quad Wukong. `peripheralBiu` owns the APB domain separately.

`J2BiuQuadSpec` models four independently stalled memory destinations plus APB.
Both two- and eight-manager cases check that a 200-cycle instruction-side wait
on XIP or DDR adds no cycles to a simultaneous data read on another memory.
With two subordinate wait cycles, that data transfer takes eight testbench
cycles both alone and concurrently. Random traffic covers all four memories;
locks are exercised on every memory and the APB domain, including progress on
other destinations during a held reservation.

### Ownership and reset contract

- A held lock blocks contenders for that memory while other managers continue
  using other memories or APB. TAS retains ownership through its read/write gap;
  release and ERROR paths cannot leave an orphaned reservation.
- `HMASTER` and `HMASTLOCK` reach the destination with their existing meanings.
  Arbitration retains the requesting physical port; it does not merge a CPU's
  I and D identities. Existing I-port access restrictions remain enforced by
  the matrix connections.
- Address ranges, LE byte lanes and endpoint responses retain their current
  behavior, including acknowledged/ignored ROM writes and XIP write errors.
- Local CPU reset drains transactions and locks before assertion. Shared BIUs,
  caches and memory controllers remain under system reset, allowing other
  cores to continue.
- The implementation uses the existing arbitration policy and introduces no
  new software-visible BIU registers. Programmable access policy can be added
  at these standalone boundaries in a later change.

### BIU resource usage

Vivado 2025.2 hierarchical synthesis reports give the following inclusive
instance counts for the integrated SoCs. Each count includes the BIU's arbiter
and ingress logic, after constants and unused fields are optimized. Single-core
Wukong has two I/D managers; quad Wukong has eight.

| BIU | Single-core LUTs | Single-core FFs | Quad LUTs | Quad FFs |
|---|---:|---:|---:|---:|
| ROM | 40 | 108 | 155 | 251 |
| SRAM | 47 | 174 | 228 | 416 |
| XIP | 49 | 161 | 189 | 409 |
| External memory | 84 | 317 | 359 | 754 |
| **Memory subtotal** | **220** | **760** | **931** | **1,830** |
| APB peripheral domain | 37 | 190 | 234 | 429 |
| **All BIUs** | **257** | **950** | **1,165** | **2,259** |

Every BIU uses zero BRAM, DSP, LUTRAM and SRL resources. All five destination
counts match their pre-change arbiter/BIU counts exactly: the standalone wrapper
adds no synthesis resources. These are integrated design measurements, not
estimates for an unconstrained standalone AHB configuration.

The Anlogic flow emits a verbose mapped-area report and mapped netlist for
inspection. TD's normal flattening removes the per-BIU LUT hierarchy; generic
mapped LUT names cannot be attributed reliably by instance-prefix counting.
Consequently, no per-BIU Tang LUT figure is inferred from the Xilinx numbers.
Tang's complete routed design uses 12,792 LUTs and 5,111 registers, versus
12,842 LUTs and 5,110 registers at the baseline (-50 LUTs, +1 register). Storage
and DSP use is unchanged: 49 9K BRAMs, 10 32K BRAMs and five DSPs.

Raw Vivado reports are `build/<board>/vivado/utilization.rpt`; extracted counts
are `build/memory-biu-validation/biu-resources.json`. Baseline reports are kept
under `build/memory-biu-validation/baseline/`.

### Implementation validation (2026-11-22)

The full Scala simulator regression passes **180 tests**, including the two
new independent-memory progress cases and the real four-core boot/TAS/reset
and CoreMark tests. Board/build-script checks pass **18 tests**. Generated RTL
checks find five named BIUs per target and exactly one arbiter inside each.
Logs are `build/memory-biu-regression.log`, `build/memory-biu-directed.log`,
and `build/memory-biu-build-tests.log`; structure checks and source provenance
are under `build/memory-biu-validation/`.

All three default FPGA implementation flows pass timing and their normal
qualification gates:

| Target | Clock | Setup slack | Hold slack | Routed LUTs | Routed registers |
|---|---:|---:|---:|---:|---:|
| Tang Primer | 32 MHz | +2.501 ns | +0.146 ns | 12,792 | 5,111 |
| Wukong single-core | 72 MHz | +0.571 ns | +0.052 ns | 9,409 | 8,301 |
| Wukong quad-core | 64 MHz | +0.659 ns | +0.045 ns | 20,735 | 16,746 |

Relative to the baseline routed designs, Wukong single-core changes by +4 LUTs
and quad-core by -1 LUT, with register counts unchanged. These small whole-chip
implementation differences occur despite identical per-BIU synthesis counts.
Both Wukong targets retain their original BRAM/DSP counts: single uses 17
RAMB36, four RAMB18 and five DSPs; quad uses 20 RAMB36, four RAMB18 and 20 DSPs.

Tang Primer and single-core Wukong pass all 15 hardware application markers
after upload and again after independent JTAG reconfiguration/flash boot,
covering ISA, cache, external memory, atomics and interrupts. Their records are
`build/memory-biu-validation/<board>/{isa-upload,isa-reboot}/`.

Quad Wukong passes the hardware shared-IRQ/private-enable, SRAM/DDR TAS and
worker reset/restart application. CPU0 also validates every CPU1–3 CoreMark
result for both seed sets and both memory placements (300 iterations per
worker, 900 total):

| Placement | Seed set | Seconds | Aggregate iterations/s |
|---|---|---:|---:|
| XIP/SRAM | Performance | 35.360440 | 25.452172 |
| XIP/SRAM | Validation | 35.564568 | 25.306086 |
| DDR3 | Performance | 170.697632 | 5.272481 |
| DDR3 | Validation | 171.254608 | 5.255333 |

The consolidated report is `build/memory-biu-validation/results.json`.
Quad UART logs, parsed worker CRCs and application backups are under its
`wukong-v1-quad/{boot,xip,ddr}/` directories. All downloads used volatile JTAG;
Tang is left on the ISA application and Wukong on the completed quad DDR3
validation application.

Validated bitstream SHA-256 values:

| Target | SHA-256 |
|---|---|
| Tang Primer | `39e4cf60cfd7a880f8e9661771344fdfb6ea29e1951c6359cdf33233f5230b46` |
| Wukong single-core | `bf20ad51886f2e243bf26b176f4ce00ff351f784466b8137735c700f4b1ce6bb` |
| Wukong quad-core | `c0c2844cb3806bf4b19e236df9fa065978666385c3405e7f9ff2ed93050246fa` |
