# CoreMark benchmark

[Project overview](../README.md) · [Development](development.md)

The hardware workflow supports Tang Primer at 32 MHz, Wukong at 72 MHz, and
ATK 超越者PRO at 32 MHz, selected with `BOARD`. Native CoreMark simulation currently supports Tang only.
Run commands from the repository root. For hardware runs, export `J2_UART_DEVICE`
with the host serial port connected to the board. The later hybrid-decoder results are recorded in
[SH-2 pipeline validation](sh2-pipeline.md#validation).

## Workload and measurement

CoreMark's unmodified algorithms are vendored from EEMBC revision
`1f483d5b8316753a742cbf5590caf5bd0a4e4777`; `third_party/coremark/UPSTREAM.json`
pins their SHA-256 hashes. The J2 port defaults to big-endian SH-2 and accepts `J2_ENDIAN=little`. Both builds use GCC with `-O2`, no
LTO, one context, volatile seeds, and a 2,000-byte static buffer. On Tang and Wukong, code and
read-only data execute from SPI XIP flash. Writable data and an 8 KiB stack
use internal SRAM. ATK executes from configuration flash by default and reserves 4 KiB
of SRAM for the stack. Startup copies initialized data and clears BSS.
The upstream legacy `coremark.md5` contains a stale digest for `coremark.h`;
the build checks the pinned SHA-256 hashes of all vendored files instead.

J2CMT measures the benchmark at PCLK/512. A CMI0 ISR extends its 16-bit
counter, and the port converts hardware ticks to microseconds outside the timed
region. The API reports 1 MHz ticks; zero or saturated readings fail validation.
The rollover ISR is included in the measured interval. See [CMT](cmt.md).
UART reporting is outside the timed region. Scores describe this XIP memory
configuration, including flash access latency.

## Build and run

```sh
. tools/env.sh
make coremark-build             # both standard seed sets; 300 iterations each
make coremark-sim               # full SoC/XIP simulation; both seed sets
export TD_HOME=/path/to/TD_4.6.7_Linux
make coremark-fpga-build        # FPGA build and timing checks
make coremark-hw                # ttyACM0 at 19200 baud; 300 iterations per seed set

make BOARD=wukong-v1 coremark-fpga-build
make BOARD=wukong-v1 coremark-hw # ttyUSB0; volatile Vivado programming and SF3 upload
```

On Tang and Wukong, `coremark-hw` reloads FPGA SRAM and replaces the dedicated application flash
image through the UART loader for each seed set. It leaves the validation
workload installed. Wukong backs up affected SF3 sectors before each upload.
Configuration flash is untouched. Clock and SRAM size come from the selected
board profile; leave `J2_CLOCK_HZ` unset to use that profile. Set `COREMARK_ITERATIONS`
to override the count. Both simulator and hardware runs must measure at least
ten seconds per seed set; the default is 300 iterations. Faster configurations may need more
iterations: the runner rejects results below ten seconds. Simulation allows
1,800 seconds of host time per seed set and two billion simulated clocks.
The CMT/SCIF regression measured 34.747184 seconds for 300 performance iterations;
its 100-iteration validation-seed check measured 11.621744 seconds. Both passed
CRCs. These checks used different iteration counts; see [CMT validation notes](cmt.md#validation-notes).
For intentional short CRC regressions, build with a smaller count and invoke
`tools/coremark.py sim` or `hardware` with matching `--iterations` and
`--allow-short`. Such runs are not reportable scores, following
[CoreMark's run rules](https://github.com/eembc/coremark#run-rules).

New results default to `build/coremark/<board>/refactored/{simulation,hardware}/`, with
logs, firmware binaries, compiler settings, CRCs, raw timer ticks, derived
iterations/second and CoreMark/MHz, RTL, and hardware bitstream/timing reports.
Both performance and validation seed sets must pass. The integer-only firmware
report truncates rates below one iteration/second; use the JSON rate computed
from the raw timer ticks for comparisons. Completion markers alone do not
establish a pass: the runner checks expected CRCs, timer readings, iteration
counts, upstream error output, and CMT ISR counts consistent with elapsed ticks.
Firmware is built under `build/sw/coremark/<board>/<clock>/<seed>-<iterations>/`.

## ATK 超越者PRO X16

The benchmark runs from the application partition at offset `0x100000` of the
configuration flash with writable data and stack in 8 KiB of SRAM. Both seed sets
use the same FPGA image. The CH340 UART loads each payload and collects its
transcript at 19200 baud. Repeat these commands with
`J2_ENDIAN=big` to measure the other CPU strap.

```sh
make BOARD=atk-s6-pro J2_ENDIAN=little COREMARK_LABEL=xip coremark-fpga-build
make BOARD=atk-s6-pro J2_ENDIAN=little COREMARK_LABEL=xip coremark-hw
```

To run from DDR3, select `ATK_COREMARK_MEMORY=ddr`. The flash-resident startup stub
copies code and constants into DDR3 before setting up data, BSS and the
stack in the same memory. Both the instruction and data buses exercise
MCB3 throughout the measured interval. Keep the DDR and XIP
measurements in separate result directories.

```sh
make BOARD=atk-s6-pro ATK_COREMARK_MEMORY=ddr COREMARK_LABEL=ddr coremark-fpga-build
make BOARD=atk-s6-pro ATK_COREMARK_MEMORY=ddr COREMARK_LABEL=ddr coremark-hw
```

### 32 MHz hardware results, 2026-12-08

The physical board ran both byte orders at 32 MHz with DDR3 CK at 312.5 MHz.
GCC 16.2.0 built each workload with `-m2 -O2`. All eight 300-iteration runs
passed the upstream CRC checks. The final CRC was `0x5275` for performance
seeds and `0x8803` for validation seeds.

| CPU byte order | Code and constants | Data and stack | Seed set | Seconds | Iterations/s | CoreMark/MHz |
| --- | --- | --- | --- | ---: | ---: | ---: |
| Big | Flash XIP | SRAM | Performance | 38.286304 | 7.835700 | 0.244866 |
| Big | Flash XIP | SRAM | Validation | 38.307024 | 7.831462 | 0.244733 |
| Big | DDR3 | DDR3 | Performance | 44.334608 | 6.766723 | 0.211460 |
| Big | DDR3 | DDR3 | Validation | 44.347184 | 6.764804 | 0.211400 |
| Little | Flash XIP | SRAM | Performance | 38.017200 | 7.891165 | 0.246599 |
| Little | Flash XIP | SRAM | Validation | 38.046848 | 7.885016 | 0.246407 |
| Little | DDR3 | DDR3 | Performance | 44.305664 | 6.771143 | 0.211598 |
| Little | DDR3 | DDR3 | Validation | 44.315120 | 6.769698 | 0.211553 |

The CMT serviced 36 interrupts per XIP run and 42 per DDR3 run. Both FPGA
images also passed the standalone DDR3 diagnostic and the ISA suite executing
from XIP and DDR3, both after UART upload and after JTAG reconfiguration.
The UART transcripts and JSON results are under `build/atk-s6-pro/hw32/{big,little}/`.

### 25 MHz hardware results, 2026-12-05

Historical measurements from on-chip ROM at 25 MHz on 2026-12-05 used GCC 16.2.0 with `-m2 -O2`.
Each run completed 300 iterations and serviced 31 CMT interrupts. Final CRCs
were `0x5275` for performance and `0x8803` for validation in both byte orders.

| CPU byte order | Seed set | Seconds | Iterations/s | CoreMark/MHz |
| --- | --- | ---: | ---: | ---: |
| Big-endian | Performance | 42.876948 | 6.996767 | 0.279871 |
| Big-endian | Validation | 42.890321 | 6.994585 | 0.279783 |
| Little-endian | Performance | 42.831360 | 7.004214 | 0.280169 |
| Little-endian | Validation | 42.844078 | 7.002135 | 0.280085 |

UART logs, timing reports, bitstreams and `results.json` are under
`build/coremark/atk-s6-pro/bram/hardware/` for big-endian and
`build/little/coremark/atk-s6-pro/bram/hardware/` for little-endian.

With code, constants, writable data and stack in the external DDR3 at
25 MHz, the same 300-iteration runs produced the following results.
Each run serviced 40 CMT interrupts and passed the upstream CRC checks.

| CPU byte order | Seed set | Seconds | Iterations/s | CoreMark/MHz |
| --- | --- | ---: | ---: | ---: |
| Big-endian | Performance | 54.033633 | 5.552098 | 0.222084 |
| Big-endian | Validation | 54.053437 | 5.550063 | 0.222003 |
| Little-endian | Performance | 53.971005 | 5.558540 | 0.222342 |
| Little-endian | Validation | 53.985443 | 5.557054 | 0.222282 |

The corresponding `results.json` and UART transcripts are under
`build/coremark/atk-s6-pro/ddr/hardware/` and
`build/little/coremark/atk-s6-pro/ddr/hardware/`.

## Tang Primer with the LE fabric (2026-11-29)

Both production CPU straps ran on the same Tang Primer at 32 MHz. GCC 16.2.0
built SH-2 firmware at `-O2` for each CPU byte order. Each run executed 300
iterations with code and constants in cached SPI XIP and data and stack in SRAM.

| CPU byte order | Seed set | Seconds | Iterations/s | CoreMark/MHz |
| --- | --- | ---: | ---: | ---: |
| Big-endian | Performance | 35.561168 | 8.436168 | 0.263630 |
| Big-endian | Validation | 35.578928 | 8.431957 | 0.263499 |
| Little-endian | Performance | 35.630608 | 8.419727 | 0.263116 |
| Little-endian | Validation | 35.620640 | 8.422083 | 0.263190 |

Each run passed the upstream CRCs and serviced 33 CMT interrupts. Final CRCs
were `0x5275` for performance and `0x8803` for validation in both modes.
Relative to the preceding BE-fabric hardware results below, the performance
score changed by +0.24% for BE and −0.21% for LE. These are single runs.

Results and UART logs are under `build/coremark/tang-primer/le-bus-final/hardware/`
for BE and `build/little/coremark/tang-primer/le-bus-final/hardware/` for LE.
[Routed area and hardware qualification](le-bus-plan.md#tang-primer-implementation-results)

## Tang Primer bi-endian hardware results (2026-11-29)

The same 32 MHz Tang Primer ran 300 iterations per seed set with each production
strap and matching firmware. GCC 16.2.0 compiled both SH-2 images at `-O2`.
Code and read-only data used cached SPI XIP, with writable data and stack in SRAM.

| CPU byte order | Seed set | Measured seconds | Iterations/s | CoreMark/MHz |
| --- | --- | ---: | ---: | ---: |
| Big-endian | Performance | 35.645888 | 8.416118 | 0.263004 |
| Big-endian | Validation | 35.648912 | 8.415404 | 0.262981 |
| Little-endian | Performance | 35.554096 | 8.437846 | 0.263683 |
| Little-endian | Validation | 35.570528 | 8.433948 | 0.263561 |

All four runs passed the upstream CRC checks and serviced 33 CMT interrupts.
The final CRC matched across byte orders for each seed set (`0x5275` performance,
`0x8803` validation). The JSON results and UART logs are in
`build/coremark/tang-primer/bi-endian/hardware/` and
`build/little/coremark/tang-primer/bi-endian/hardware/`, respectively.

## Faster XIP hardware validation (2026-11-21)

Both boards pass the performance and validation seed sets with **1,000
iterations per seed**. Tang uses a 32 MHz SoC clock and 16 MHz XIP SCK;
This historical Wukong run used the shared MMCM at 70 MHz with 35 MHz XIP
SCK; the current profile has returned to separate MMCMs at 72 MHz. All four runs
exceed ten seconds, pass the expected CRCs, and service 110 CMT rollover
interrupts, consistent with the measured elapsed time.

| Board | Seed set | Time (s) | Iterations/s | CoreMark/MHz |
| --- | --- | ---: | ---: | ---: |
| Tang Primer | Performance | 115.537600 | 8.655191 | 0.270475 |
| Tang Primer | Validation | 115.924960 | 8.626270 | 0.269571 |
| Wukong | Performance | 52.816464 | 18.933490 | 0.270478 |
| Wukong | Validation | 52.993565 | 18.870216 | 0.269575 |

Firmware, UART logs, CRCs, timer counts, RTL and timing reports are archived in
`build/coremark/tang-primer/xip16/hardware/` and
`build/coremark/wukong-v1/clock70-xip35/hardware/`. The corresponding
`restored/` directories record restoration and ISA validation of the normal
test applications. FPGA programming is volatile; configuration flash is
unchanged.

These runs used `COREMARK_ITERATIONS=1000`. Reproducing the historical Wukong
result requires its archived 70 MHz bitstream and matching board profile;
the current 72 MHz profile produces a different workload timing. Restoration
was a separate upload of each board's ISA test application.

## INTC validation on Wukong (2026-11-19)

The earlier 72 MHz FPGA passed both seed sets with 300 iterations, cached SPI XIP code
and internal SRAM data/stack. Both exceed ten measured seconds and pass all
expected CRCs; each services 33 CMT rollover interrupts.

| Seed set | Time (s) | Iterations/s | CoreMark/MHz |
| --- | ---: | ---: | ---: |
| Performance | 15.720369 | 19.083522 | 0.265049 |
| Validation | 15.772302 | 19.020686 | 0.264176 |

Results, UART logs, firmware, RTL and routed timing reports are archived in
`build/coremark/wukong-v1/intc-closeout/hardware/`. Per-seed `*-board/` directories
contain volatile programming logs and SF3 backups. The validation application
was restored and passed INTC/ISA checks; evidence is in the adjacent `restored/`
directory. These recorded runs used the earlier timing-qualified 72 MHz bitstream.

The updated Tang workflow also passes both one-iteration native simulation
seeds under `build/coremark/tang-primer/intc-closeout/simulation/`. These are
short CRC regressions; the prior full-duration Tang qualification is recorded in
[the PPB/INTC reference](ppb-intc.md#firmware).

## Both-board hardware confirmation (2026-11-19)

Both standard seed sets were rerun on both physical boards with **300 iterations
per seed** using the existing timing-qualified bitstreams. All four runs pass
the expected CRCs and exceed ten measured seconds. CMT ISR counts agree with
the timer readings.

| Board | Clock (MHz) | Seed set | Time (s) | CoreMark/MHz | CMT interrupts |
| --- | ---: | --- | ---: | ---: | ---: |
| Tang Primer | 32 | Performance | 34.766304 | 0.269658 | 33 |
| Tang Primer | 32 | Validation | 34.883072 | 0.268755 | 33 |
| Wukong | 72 | Performance | 15.720369 | 0.265049 | 33 |
| Wukong | 72 | Validation | 15.772302 | 0.264176 | 33 |

Results, UART logs, firmware, RTL and timing evidence are in
`build/coremark/{tang-primer,wukong-v1}/board-confirmation/hardware/`.
The corresponding top-level logs are `build/coremark-tang-board-hw.log` and
`build/coremark-wukong-board-hw.log`. Both normal validation applications were
restored and passed their INTC/ISA checks; Tang also passed a fresh volatile
reboot. Restore evidence is under each board's `board-confirmation/restored/`.

## Historical cached-XIP comparison

**CoreMark/MHz = (iterations / elapsed seconds) / clock frequency in MHz.**
The historical matched ten-iteration, 32 MHz regression results are:

| Seed set | VHDL reference simulator, zero-wait RAM | SpinalHDL FPGA, cached XIP |
|---|---:|---:|
| Performance | **1.885426 CM/MHz** | **0.417846 CM/MHz** |
| Validation | **1.880480 CM/MHz** | **0.416971 CM/MHz** |

Both implementations pass all algorithm CRC checks. The VHDL run executes code
from zero-wait-state RAM, while the SpinalHDL run executes through the two-way
XIP cache, so this is a system-level comparison rather than an isolated CPU-core
benchmark. Both runs are shorter than ten seconds and are not reportable
CoreMark scores. Sources are `build/coremark/vhdl-independent/results.json` and
`build/coremark/spinal-cache-independent/hardware/results.json`.

## Comparing results

The original results are preserved under `build/coremark/baseline/` and in
`build/coremark/baseline-2cfc302.tar.gz`. Set `COREMARK_LABEL` to choose a separate
destination for another candidate, using the same iteration counts. Compare
matching result files with:

```sh
make coremark-compare \
  COREMARK_BASELINE=build/coremark/baseline/hardware/results.json \
  COREMARK_CANDIDATE=build/coremark/tang-primer/refactored/hardware/results.json
python3 -m unittest discover -s tools -p test_coremark.py -v
```

Comparison rejects mismatched firmware hashes, compiler settings, seed sets,
iteration counts, boards, clock frequencies, and execution environments. Older
reports without a board field are treated as Tang Primer. Reuse the
saved firmware binaries when testing CPU changes.

## Pre-refactor baseline

The pre-refactor CPU at `2cfc302` passed both one-iteration simulations and
ten-iteration FPGA runs at 32 MHz. Its XIP performance and validation results
were **0.007764 CM/MHz** and **0.007752 CM/MHz**, respectively. Both passed the
upstream CRC checks and minimum duration requirement. The timer-enabled FPGA
passed timing with 0.384 ns setup and 0.104 ns hold slack. Logs and binaries
are under `build/coremark/baseline/`.

## Tang UDI breakpoint regression

Run these cases on a single-core Tang with the UDI bitstream. The runner uses
pySerial for the console and a SuperH-capable OpenOCD for the FT232H probe,
which it selects by serial number. The runner uses `openocd` on `PATH`.
Use `SH_OPENOCD` or `--openocd` to select another executable.
CoreMark prints its results on the separate Tang console at 19200 baud.
Select that console with `J2_UART_DEVICE` or pass `--device PORT` for a single run.

```sh
python3 tools/udi_coremark.py --seed 0x4952
python3 tools/udi_coremark.py --gdb sh-none-elf-gdb --memory sram
python3 tools/udi_coremark.py --gdb sh-none-elf-gdb --memory xip
python3 tools/udi_coremark.py --gdb sh-none-elf-gdb --memory sdram
```

The seeded SRAM case issues a forced BREAK at four pseudorandom delays and
resumes to a different hardware PC breakpoint each time. It also exercises
both break causes in the CMT0 interrupt handler. A hardware breakpoint stops
before the counter increment. A temporary two-instruction loop holds the
handler there for a forced BREAK. The test restores the instructions, breaks
at the interrupted PC after RTE, and checks that R0, R1, SP and SR were restored
and the counter advanced once.

GDB loads the ELF into SRAM or SDRAM, verifies its sections against target
memory, reads application registers and resumes through hardware breakpoints
at `iterate`, `core_bench_matrix` and the return from `main`. The XIP case
executes from SPI flash at `0x100F0000` with its data and stack in SRAM. It
verifies the boot ROM and the erased final 64 KiB sector before programming
the test image. After the run it erases the sector and verifies its contents.

All four cases check the OpenOCD stop reasons and the console output from
300 performance-seed iterations. Expected CRCs are `E714` (list), `1FD7`
(matrix), `8E3A` (state) and `5275` (final). The CMT interrupt count must
agree with elapsed timer ticks. Debug stops affect elapsed time. The UART
transcript and debugger logs are under `build/tang-primer-udi/probe/coremark-*`.

On the 32 MHz Tang, the seeded SRAM case (`0x4952`) and all three GDB cases
passed with those CRCs. In the CMT handler both break causes stopped at
`0x8068`, and the counter advanced from 6 to 7 across RTE.
