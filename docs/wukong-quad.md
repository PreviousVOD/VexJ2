# Wukong quad-core BIU validation plan

Status: quad-core target, APB core control, packed private system information and
IPC integration implemented, 2026-11-21. Real four-core startup/TAS simulations
pass; FPGA implementation results are recorded below. Ethernet remains deferred.

## Scope

Add `wukong-v1-quad` as a separate board target on the same physical Wukong
board. CPU0 boots the system and explicitly releases CPU1–3 as workers.
The first objective is validation of destination arbitration, locked TAS
sequences and independent-domain progress with real CPUs. Ethernet development
is deferred. This is a CPU0-led worker system, not an SMP operating-system port.

Keep the existing `wukong-v1` target. Reuse its physical pins, DDR3 controller,
clock/reset logic, SF3 application flash, SCIF and CMT. The quad target uses
64 MHz for timing margin with default placement/routing; the single-core target
remains at 72 MHz. Four-core timing and resource fit are measured independently.

## Architecture

Four `J2Core` instances retain separate I/D ports and private PPB/INTC instances.
Use eight matrix ingress ports with globally unique, static HMASTER values:

| Core | Instruction manager | Data manager |
|---|---|---|
| CPU0 | 0 | 1 |
| CPU1 | 2 | 3 |
| CPU2 | 4 | 5 |
| CPU3 | 6 | 7 |

The existing four-bit HMASTER field is sufficient. The fetch and memory plugins
are configurable with default IDs 0/1; the quad SoC validates uniqueness at
elaboration. `coreId`/`coreCount` independently describe the processor topology. Do not pair I/D ports by
giving them the same ID. The generic arbiter retains ownership by physical
ingress and routes responses independently of HMASTER.

```mermaid
flowchart LR
  CPU["CPU0–3<br/>private PPB / INTC per CPU"] --> M["AHB5 routing matrix<br/>8 I/D ingress ports"]
  M --> R["ROM arbiter → shared BootROM"]
  M --> S["SRAM BIU → shared SRAM"]
  M --> X["XIP arbiter → shared read cache / SF3"]
  M --> D["DDR BIU → existing AHB / MIG bridge"]
  M --> P["Peripheral BIU → AHB / APB4 bridge"]
  P --> APB["APB4 matrix<br/>SCIF / CMT / PIO / SPI / cache control / IPC / core control"]
  APB --> C["Core control: CR reset bits / reset-table bases"]
  APB --> IPC["One APB4 IPC peripheral<br/>four FIFO/register banks"]
  IPC --> INTC["One held-level IPC request per private INTC"]
```

Use stand-alone `J2Biu` boundaries for SRAM, DDR and the APB domain so all three
locked destinations exercise the system wrapper. Keep them outside the generic
AMBA routing matrix. The current BIU composes the generic round-robin arbiter;
it does not yet implement programmable access-control policy. Shared ROM and
XIP remain independently arbitrated. Only D ports reach APB;
instruction attempts to access those regions fault. IPC is an APB4 slave behind
the peripheral matrix and shares that domain's BIU. One peripheral contains
per-core CR/SR/WDATA/RDATA banks at a 0x10 stride. WDATA writes enqueue; local
RDATA reads dequeue. COUNT strictly above the programmed watermark sets the
bank's sticky W1C flag, and IE gates its local IRQ. WDATA reads return the newest
queued word, or zero when empty, without dequeuing. Software guarantees local-only
RDATA consumption; there is no IPC caller check or AHB access guard. Full writes
drop the new word without a bus fault and set sticky SR.OVERRUN (bit 1, W1C).
Lossless delivery requires software flow control.

There is one shared XIP read cache. Shared writable state lives in uncached
SRAM/DDR; no private data caches or coherency protocol are introduced. Keep
executable code immutable after workers start. CPU0 alone manages flash/cache
control during the tests. Shared UART/CMT/PIO interrupt requests initially go
to CPU0. Each core will also receive its own IPC FIFO interrupt through its
private INTC. IPC polling remains available for initial startup diagnostics.

## Boot and reset contract

The button retains the existing Wukong whole-system reset path through MMCM,
MIG readiness and `proc_sys_reset`. All shared fabric/peripheral state resets
with the SoC. CPU0 starts at the normal BootROM vectors; secondary cores start
held in reset.

`J2CoreControl` is a stand-alone APB4 peripheral at the profile's
`coreControlBase` (`0xff009000`). There is no HMASTER/caller filtering; software
assigns control ownership to CPU0. Each register is 32 bits:

| Offset | Register | Behavior |
|---|---|---|
| `0x00` | CR | RW reset requests, bits 1–3 for CPUs 1–3; reset value `0xe`. Bit 0/reserved bits read zero and ignore writes. |
| `0x04 + 4*n` | RESET_VECTOR[n] | RW address of core n's SH-2 reset table; reset value zero; low two bits hardwired zero. |

CR/vector writes honor APB byte strobes. Reserved/misaligned offsets read zero
and ignore writes; the peripheral never stalls or raises PSLVERR. A table has
initial PC at +0 and initial SP at +4. CPU0 writes tables/code/stacks before
clearing the appropriate reset bits. Each CPU snapshots its table base on reset
exit and performs the two reset reads through its D bus. Later vector-register
writes affect the next reset only; ordinary addresses 0/4 are not remapped. VBR
still initializes to zero. `sw/include/core_control.h` provides access helpers.
There is no descriptor block, stackless worker BootROM dispatcher or caller-ID
register in this shared peripheral.

A running secondary reset is cooperative at the bus level. The core stops new
pipeline work, finishes an active TAS RMW, and drains both instruction and data
transactions before reporting readiness. The board then asserts only that CPU's
reset. A pending reset request is retained until serviced even if software clears
CR while draining. Per-core reset synchronizers assert asynchronously and release
after two local clock edges. Shared mailboxes, memory, bridge and BIUs stay live.
CR reports the requested state, not an acknowledgement of reset completion.
Software must arrange shutdown acknowledgement before reclaiming a worker's
memory; hardware reset does not release software mutexes. CPU0 has no private
reset bit. Its vector register resets to zero on whole-system reset, so this
initial design always starts CPU0 from BootROM.

Each private PPB exposes a read-only **System Info** word at `0xffffe000`:

| Bits | Field |
|---|---|
| `15:0` | Local core ID (0–3) |
| `31:16` | Total core count (4) |

Single-core configurations return `0x00010000`. Writes are ignored and reserved
words in `0xffffe000–0xffffe0ff` read zero. PPB remains data-only and requires
aligned word accesses. `sw/include/system_info.h` lets every worker use the same
entry function and select its mailbox/per-core state without shared-bus identity
metadata. Shared peripherals interrupt CPU0; the IPC source is private to each
bank's destination core.

## Build

```sh
make BOARD=wukong-v1-quad fpga
```

Output is isolated under `build/wukong-v1-quad/`. The board owns its profile,
Tcl entry point and `Generate_WukongQuad`, reusing the physical Wukong pin/MIG
files through explicit relative paths. `J2Wukong` accepts a board-local SoC
factory; the single-core and quad peripheral compositions remain separate.
The default image embeds the ordinary BootROM and leaves workers held until
an application programs core control. No application flash is overwritten by
building this target.

## Implementation and validation sequence

1. **BIU tests first.** Extend the existing bus tests to eight ingress ports
   with the proposed identities. Exercise simultaneous traffic, response
   routing, waited transfers, locked IDLE gaps, HREADY-qualified unlock,
   error responses, byte lanes, and system reset. Use bounded transactions to
   check round-robin progress; do not claim fairness for an indefinitely held
   lock. Prove traffic continues at unrelated destinations. Add regression
   cases for any defects found before constructing the quad target.

   **Prerequisite before step 2: banked IPC FIFO peripheral.** Implement one
   APB4 slave with per-core CR/SR/WDATA/RDATA banks at 0x10 spacing. CR controls
   IE and watermark; SR exposes W1C IF/OVERRUN and count. Trigger on COUNT > WATERMARK.
   Software guarantees local-only word reads of RDATA. WDATA reads peek at the
   newest queued word, or return zero when empty. Full writes drop the incoming
   word and set OVERRUN at SR bit 1, without waiting or raising a bus error.
   Peripheral RTL, software helpers and simulation tests are implemented; see
   [mailbox behavior and validation](ipc-mailbox.md). Quad-board attachment follows
   in step 2.

2. **Board and CPU composition — implemented.** `wukong-v1-quad` instantiates
   four CPUs, eight unique manager IDs, SRAM/DDR/APB BIUs, shared ROM/XIP,
   one mailbox peripheral and APB core control. The board checks BRAM mapping
   for all four microcode ROMs and retains the DDR CDC/DRC checks.

3. **Startup path — implemented and simulated.** APB reset/table registers
   replace the earlier native-AHB descriptor proposal. Real-core tests cover
   SRAM/DDR vector reads, common worker entry using PPB identity, private stacks,
   sequential/simultaneous release and reset with outstanding APB polling.
   A directed core test requests reset during a waited fetch and a locked TAS;
   readiness follows transaction/RMW completion, then reset uses a new table.

4. **Broader four-core BIU acceptance — remaining.** The initial ROM test uses real SH-2
   TAS on SRAM/DDR counters; extend it with all byte lanes and APB test registers.
   Add a dedicated application using real SH-2
   `TAS.B` plus byte-store unlock. Run shared counters and mutual-exclusion
   checks in SRAM, DDR and ordinary RW APB test registers. The APB test bank
   must not implement an atomic operation itself: exclusion must come from
   the BIU. Vary the byte lane and verify neighboring bytes survive. Use
   separate lock domains and cross-domain instruction placement to stress TAS
   completion with a blocked/deferred fetch. Check exact final totals, per-core
   progress, bounded timeout failure reporting and independent-domain activity.
   CPU0 owns SCIF output; workers publish results in shared memory and notify
   it through IPC FIFOs, with explicit publication ordering.

5. **Simulation and FPGA acceptance.** Run the application against the quad SoC
   with randomized memory waits, then qualify the real DDR bridge path and
   existing single-core ISA/boot regressions. Synthesize first to assess fit,
   then place/route at 64 MHz and check timing, CDC, BRAM mapping and DRC. Load
   volatile bitstreams on the Wukong cable and validate through `/dev/ttyUSB0`.
   Record bitstream/application hashes, resources and repeated test outcomes.
   Any clock reduction needed for four-core routing is a separate decision;
   do not silently alter the existing board's clock configuration.

The existing core already defers new fetch requests during TAS and permits its
microcode continuation to advance while fetch is pending. That is useful prior
work, not proof of four-core progress: the cross-domain contention tests remain
a required acceptance criterion. Likewise, an exact counter alone is not proof
that unrelated BIUs remain independent; check both properties explicitly.

## References in this repository

- [Wukong board](wukong-v1.md)
- [AHB5 ownership, arbitration and reset contract](ahb5.md)
- [APB4 and stand-alone BIU boundaries](apb.md)
- `J2ApbFabricSpec`, `Ahb5Spec` and `J2AtomicBusSpec`

## Step 1 validation results

`J2BiuQuadSpec` instantiates eight independent AHB managers, three stand-alone
`J2Biu` boundaries, two modeled native AHB memory targets and an actual
AHB5-to-APB4 bridge/matrix feeding two modeled peripherals. It uses the current
32-bit SH-2 bus profile, including BE32 APB byte lanes, IDs 0–7 and D-only APB
connectivity. These are bus drivers, not four instantiated CPU cores.

Seven new tests pass:

- 48 randomized rounds of eight concurrent transactions, checking downstream
  identities, data-phase ownership, attributes and exactly-once effects.
- 128 transfers with all eight ports repeatedly requeued and bounded service.
- Each D port holding each BIU through IDLE gaps while another domain progresses;
  on native memory, the same CPU's I port must wait for its D port's reservation.
- Leading locked IDLE and HREADY-qualified release through waits and ERROR.
- Four competing TAS-style byte RMW sequences at all four byte lanes in all
  three domains: exactly one observes zero and neighboring bytes survive.
- Concurrent slave/decode errors, forbidden I-to-APB accesses and a retained
  lock after an APB ERROR until explicit release.
- Whole-system reset with locked/queued/waited transactions, followed by fresh
  traffic with no stale response or delayed write effect.

The focused regression passes **26 tests** across `J2BiuQuadSpec`, `Ahb5Spec`,
`J2ApbFabricSpec`, `J2AhbBoundarySpec` and `j2.bus.apb.Apb4Spec`. No production
RTL change was needed. Log: `build/biu-quad-regression.log`.

Run from `spinal/` with `../tools/local/bin` on PATH:

```sh
../tools/local/bin/sbt -batch 'testOnly j2.bus.J2BiuQuadSpec j2.bus.Ahb5Spec j2.bus.J2ApbFabricSpec j2.bus.J2AhbBoundarySpec j2.bus.apb.Apb4Spec'
```

The new suite also participates in the normal `sbt test` flow. These results
qualify the bus composition under the modeled protocol traffic; real four-core
TAS/fetch progress, MIG integration, timing and FPGA validation remain later
acceptance criteria. No FPGA image was changed in step 1.


## Quad simulation

`WukongQuadSpec` builds `sw/tests/quad_boot.c` with the standard C startup as a
simulation ROM, then runs the complete four-core SoC through the real AHB/CDC/MIG
bridge and a native MIG model with randomized independent command/data waits.
CPU0 initializes shared BSS once. Workers enter directly through their tables,
report private SPs through shared memory and send tokens via IPC. One vector
table lives in DDR; the others are in SRAM. All four CPUs increment TAS-protected
SRAM/DDR counters to exactly 64, then CPU0 resets/restarts workers without
clearing shared state. Three simulation seeds pass. `J2ResetControlSpec` covers
reset requests during waited instruction fetch and a locked read-modify-write.
`J2CoreControlSpec` covers the full 32-core APB register/byte-lane layout;
`J2SystemInfoSpec` checks packed single/quad identities and read-only behavior.

```sh
cd spinal
../tools/local/bin/sbt 'testOnly j2.board.WukongQuadSpec j2.core.J2ResetControlSpec j2.periph.J2CoreControlSpec j2.core.ppb.J2SystemInfoSpec'
```

These simulations are not a substitute for the broader step 4 application or
physical-board acceptance. No quad image has been programmed onto the board yet.

## FPGA implementation results (2026-11-21)

The complete `sbt test` regression passes **175 tests**, including all existing
single-core suites, the packed System Info block, reset drain during waited
fetch/TAS, and the three-seed real quad SoC test. Board-profile/build-flow/software
helper checks pass **20 Python tests**. No physical board has been programmed.

The initial 72 MHz design fits XC7A100T but does **not meet 72 MHz with default
placement/routing**. The comparison below uses the identical synthesis checkpoint
(SHA-256 `640ab7ecc2e876d3ab09c5a962486b30a8213be4d4b45c785d17b273149a0a55`),
including the per-core reset synchronizers and packed System Info:

| Implementation directives (place / phys-opt / route) | Setup WNS | Hold WHS | Setup failing endpoints |
|---|---:|---:|---:|
| Explore / AggressiveExplore / Explore | +0.016 ns | +0.037 ns | 0 |
| Default / Default / Default | -0.111 ns | +0.050 ns | 6 |

The default run has zero hold failures. Reset recovery no longer fails; the
worst setup path is CPU1 EX register selection to the fetch register clock enable
(`J2SchedulePlugin_allocation_graph_stages_1_up_EX_regY_reg[1]` →
`J2FetchPlugin_allocation_next_reg[6]/CE`), with 30 logic levels and 13.642 ns
data-path delay. Per-core reset synchronization alone is therefore insufficient
for the requested default implementation flow at 72 MHz. The earlier initial
quad revision failed default setup by 0.396 ns, but that revision also predates
the packed System Info and retained reset request, so it is not a controlled
reset-only comparison.

Default routed resource usage:

| Resource | Used | Device utilization |
|---|---:|---:|
| LUTs | 20,813 | 32.83% |
| Flip-flops | 16,832 | 13.27% |
| BRAM tiles (36 Kb equivalents) | 22 | 16.30% |
| DSP48 | 20 | 8.33% |

The board and common flow retain **default directives**. At 72 MHz, the failed
timing gate prevented creating a default-flow bitstream/completion marker. The high-effort
run passed DRC, CDC, bus-skew and timing checks and produced a bitstream, preserved
only under `build/wukong-v1-quad/timing-compare/explore/`; it has not been loaded.
Stale high-effort bitstream/checkpoint files were removed from the default output
directory so they cannot be mistaken for the default result.

Reports are under `build/wukong-v1-quad/timing-compare/{default,explore}/`.
Logs: `build/quad-full-regression.log`, `build/quad-build-final.log` (high-effort),
and `build/quad-default-impl.log`. The high-effort bitstream SHA-256 is
`0137319710f70a44a44241e9e3587b0ccbaff624d5ed1f9d70d9265c9c6ebe06`.

The quad target has subsequently been reduced to **64 MHz**, retaining default
implementation settings and the existing CPU datapath. Its SoC MMCM uses a
50 MHz input, multiply by 16 (800 MHz VCO), and divide by 12.5. The separate
DDR MMCM and 83.333 MHz MIG UI clock are unchanged. Firmware clock constants
and timing constraints are generated from the quad board profile. The quad
simulation uses the corresponding 64 MHz / 83.333 MHz clock ratio.

The 64 MHz build passes with **Default / Default / Default** directives:

| Check | Result |
|---|---|
| Setup WNS / failing endpoints | +0.324 ns / 0 |
| Hold WHS / failing endpoints | +0.019 ns / 0 |
| Pulse-width slack / failing endpoints | +0.251 ns / 0 |
| CDC / bus skew / DRC gates | Pass |
| Quad firmware simulation | All three randomized seeds pass |
| Board-profile and build-flow tests | 18 pass |

Routed resources are 20,734 LUTs (32.70%), 16,833 flip-flops (13.28%),
22 BRAM tiles (16.30%), and 20 DSPs (8.33%). XIP SCK is now 32 MHz after
BootROM selects the divide-by-two setting.

The generated bitstream is
`build/wukong-v1-quad/vivado/j2_wukong_v1_quad.bit`, SHA-256
`fed2e80d0737953dff640dda5f6da66f25628a55633307e8fbf8b9e9cfbd1d37`.
Routed reports are in `build/wukong-v1-quad/vivado/`; logs are
`build/quad-64-build.log` and `build/quad-64-sim.log`. This bitstream was later
programmed for the CoreMark runs below. The complete 175-test regression above was
run before the clock change; the quad integration test was rerun at 64 MHz.

Broader step 4/physical-board validation remains pending.

## Three-worker CoreMark

`sw/coremark` supports `QUAD=1` using the unchanged upstream CoreMark parallel
execution hooks. CPU0 initializes three separate 2,000-byte work areas in SRAM,
boots CPU1–3 with private 2 KiB stacks, and sends one context pointer to each
worker through its mailbox. Each worker runs `iterate()` and publishes its
results before sending CPU0 a completion message. CPU0 accepts completions in
any order, checks each context's CRCs, and owns CMT timing and UART output.
Context indices `[0]`, `[1]`, `[2]` correspond to CPU1, CPU2, CPU3.

The aggregate score is total iterations across the three workers divided by
one elapsed interval, including mailbox dispatch and collection. CPU0 performs
no CoreMark iterations. Code and read-only data execute from shared cached SPI
XIP; data, contexts, and all four stacks use shared SRAM. CPU0's CMT ISR extends
the timer over rollovers. Upstream source hashes are checked before each build.

With a qualified quad FPGA build already available, run both seed sets:

```sh
python3 tools/quad_coremark.py --iterations 300 \
  --output build/coremark/wukong-v1-quad/64mhz-workers
```

This programs the FPGA through volatile JTAG, backs up the affected SF3 sector
before each application upload, and collects UART transcripts, image hashes,
CRC checks, CMT rollover checks, and aggregate rates in `results.json`.
Both runs must last at least ten seconds. Each worker executes the specified
iteration count, so 300 iterations means 900 total.

The short ROM-resident simulator regression exercises the same worker/collector
port with one iteration per worker and accelerated UART; it checks all nine
algorithm CRCs and completion, but is not a reportable performance measurement:

```sh
cd spinal
PATH="$PWD/../tools/local/bin:$PATH" ../tools/local/bin/sbt \
  'testOnly j2.board.WukongQuadSpec -- --tests *CoreMark*'
```

For DDR3 execution, add `--memory ddr`. The application retains an XIP copy
stub and relocates code/read-only data and initialized data into DDR3, clears
DDR BSS, and uses DDR stacks for all four CPUs. The timer ISR and worker vector
tables also reside in DDR. BootROM and FPGA logic are unchanged. The benchmark
timer starts after relocation, worker startup, and dataset initialization.

```sh
python3 tools/quad_coremark.py --memory ddr --iterations 300 --timeout 1800 \
  --output build/coremark/wukong-v1-quad/64mhz-ddr-workers
```

Hardware results on 2026-11-21, with the default-flow 64 MHz bitstream:

| Placement | Seeds | Iterations per worker / total | Elapsed seconds | Aggregate iterations/s |
|---|---|---:|---:|---:|
| XIP code, SRAM data/stacks | Performance | 300 / 900 | 35.332280 | 25.472457 |
| XIP code, SRAM data/stacks | Validation | 300 / 900 | 35.559320 | 25.309820 |
| DDR3 code/data/stacks | Performance | 300 / 900 | 170.930744 | 5.265290 |
| DDR3 code/data/stacks | Validation | 300 / 900 | 171.468904 | 5.248765 |

All four runs pass all three algorithm CRCs on all three workers. Final CRCs also
agree across workers: `0x5275` for performance and `0x8803` for validation.
CPU0 handled 67 CMT interrupts in each XIP/SRAM run, and 326/327 in the DDR3
performance/validation runs. Rates above use microsecond timer
ticks rather than the upstream integer-only UART rate. Reports and transcripts
are under `build/coremark/wukong-v1-quad/64mhz-workers/` and
`build/coremark/wukong-v1-quad/64mhz-ddr-workers/`.

The DDR3 placement takes 4.84× / 4.82× as long for performance/validation.
Both comparisons use the same FPGA bitstream, CPU clock, compiler optimization,
work size, and iteration count. This changes both instruction and data placement;
it does not isolate instruction fetch alone. The DDR path has no general cache
and serializes accesses through the AHB-to-MIG clock-domain bridge, while the
XIP path has the shared 4 KiB instruction/read cache. No CPU or FPGA logic was
changed for this measurement. The board was left on the DDR3 validation image;
SF3 backups are preserved in each run directory.

The one-iteration, three-worker ROM/SRAM simulator regression passes, including
all nine algorithm CRCs and the mailbox completion checks. It uses a ten-minute
test-harness timeout because a full quad-CPU RTL benchmark takes minutes on the
host. Its expected under-ten-second CoreMark warning is not a performance result.
The result parser, image validation, and uploader checks pass 24 Python tests.
