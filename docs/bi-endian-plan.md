# Bi-endian SH-2 implementation plan

This document records the original BE32 implementation. The current bus and register ABI is described in the [LE fabric migration](le-bus-plan.md).

Research baseline `fffdcf3`. The requested interface is an external mode input on the reusable core. The requested software toolchain is one crosstool-NG multilib build. The reset sampling point, bus convention and device register ABI below are proposed design decisions.

## Core and bus contract

Expose `io.littleEndian` on each `J2Core`. Low selects big-endian (BE), high selects little-endian (LE). Sample the synchronized level once per local reset release, before either reset-vector read. Publish that captured bit through the reset service. The SoC may tie the input to a constant or drive it from a register or synchronized strap. A SoC that wants to select another image holds the core in reset, sets the mode and vector table, then releases it. The current mode applies through reset drain, including the final beat of a locked TAS. Changing the pin during execution takes effect on the next release. A live switch that preserves execution context would need a separate architectural contract for prefetched opcodes, the stack and the resume PC. [Core reset and fetch contracts](cpu-architecture.md)

Use the existing 32-bit BE32 physical lane convention on both core AHB ports in both modes. Every byte keeps its address in ROM, flash, RAM and shared memory. For example, byte address `A+0` of an aligned word always uses bits 31–24. The core changes how it interprets the addressed bytes. This lets cores share a fabric, a cache and memory controllers even when their straps differ. An SoC with a native little-endian AHB lane convention would need a lane adapter at the integration boundary. Arm defines these bus lane mappings independently of the software image format. Renesas documents both SH memory layouts, natural alignment and sign extension in sections 3.1–3.2, and makes LE availability product-specific. [Arm IHI0033C §6.2, tables 6-1 and 6-3](https://documentation-service.arm.com/static/6141bf0d674a052ae36ca811) · [Renesas SuperH software manual, pp. 17–18](isa/REN_rej09b0171_superh_MAH_20040630.pdf)

For bytes `80 01 23 F4` at ascending addresses from aligned `A`, the bus word is `0x800123F4` in either mode. Expected architectural results are:

| Operation | BE | LE |
| --- | --- | --- |
| MOV.B at A | 0xFFFFFF80 | 0xFFFFFF80 |
| MOV.W at A | 0xFFFF8001 | 0x00000180 |
| MOV.W at A+2 | 0x000023F4 | 0xFFFFF423 |
| MOV.L at A | 0x800123F4 | 0xF4230180 |
| Store longword 0x12345678, bytes at A through A+3 | 12 34 56 78 | 78 56 34 12 |

## Implementation sequence

1. **Build and qualify the multilib toolchain.** Use the generic SuperH bare-metal sample from crosstool-NG with its standard CPU multilib list, both byte orders, Newlib and C++ support. Include cross-GDB and use the latest GCC, binutils and GDB supported by the pinned release. Keep the repository-local `sh-none-elf-` prefix as an alias. Firmware selects its own ISA and byte order explicitly. [Toolchain configuration and validation](development.md#toolchain)

   The original GCC 13.3.0 assembled and linked a freestanding probe for both flags. Two MOV immediates followed by `.long 0x12345678` emitted `e0 12 e1 34 12 34 56 78` under `-m2 -mb` and `12 e0 34 e1 78 56 34 12` under `-m2 -ml`. Its `-print-multi-lib` reports only the default directory. A C probe dividing two volatile unsigned integers linked under BE. The LE link rejected the BE division helper from the same archive. The crosstool-NG 1.29.0 installation passed the default link and 61 CPU/endian link checks. With GCC 16.2.0 the two SH-2 modes pulled the division helper from `mb/m2/libgcc.a` and `m2/libgcc.a` respectively, and GDB 17.2 disassembled both binaries. [GCC SH options](https://gcc.gnu.org/onlinedocs/gcc/SH-Options.html)

2. **Implement the core input, fetch and operand conversion.** Wire the input through standalone generation, board instantiations and simulation fixtures. Tie existing board builds low by default. In IF, select the halfword by PC bit 1 exactly as dictated by the physical lanes, then swap the two bytes of that opcode in LE. Apply the same operation to the buffered second instruction. In MA, select the addressed byte or halfword first, convert the selected width, then sign-extend. On stores, convert before replicating subwords onto HWDATA. Keep the UBC completion event in architectural operand order on reads and writes. Use these paths for reset vectors, exception vectors and frames, RTE, literal pools and MAC operands. A constant strap should allow synthesis to fold the conversion logic. [Fetch](../spinal/src/main/scala/j2/core/fetch/J2FetchPlugin.scala) · [Memory and boot reads](../spinal/src/main/scala/j2/core/execute/J2MemoryPlugin.scala) · [Reset sequencer](../spinal/src/main/scala/j2/core/J2ResetPlugin.scala)

3. **Define device and debug access.** For the existing SoCs, keep the published MMIO byte layout fixed BE, including private PPB registers. Provide width-specific firmware accessors that convert the numeric value exactly once and issue one volatile access of the documented width. For example, writing `0x1234` to a CMT register emits bytes `12 34` at its address from either firmware build. Exercise SCIF FIFO side effects, I²C byte registers, packed CMT halfwords, UBC BBR, INTC, SPI, cache control, mailbox and worker reset/vector registers. Audit C and assembly callers. ASE RAM and XIP are executable memory and use the selected CPU order. UDI's hardware-side handler/SP reads and saved-R0 write bypass the CPU load/store path and need explicit conversion. Preserve raw monitor payload bytes during upload and the existing scan/container framing. Supply a matching monitor when changing mode across local reset, since the transport retains a completed image. [APB access contracts](apb.md) · [PPB bridge](../spinal/src/main/scala/j2/core/ppb/J2Ppb.scala) · [UDI entry and loader](udi.md)

4. **Build matched firmware and boot images.** Drive C, assembly and final link from the same explicit endian setting. Replace fixed `OUTPUT_FORMAT("elf32-sh")` scripts with endian-selectable output. Keep BE and LE build products separate and check the ELF header before converting to raw binary. The ROM hex writer packs four file bytes into a physical BE32 bus word, so its packing applies to both images. The XIP header, UART upload lengths and ASE container have independently specified byte orders. Preserve their encodings and carry the ELF-derived payload bytes verbatim. Update the boot ROM's flash calibration comparison, which currently constructs a BE longword from four reference bytes. A selectable board boots with either a matching ROM build or SoC logic selecting the matching vector table and boot code. [ROM packer](../tools/gen_verilog_rom.py) · [Image packer](../tools/xip_image.py) · [Flash calibration](../sw/bootrom/flash.c)

5. **Validate one generated selectable core in both modes.** Start with independently specified byte arrays and the assembled opcode probe above. Exercise direct fetch at both halfword offsets, sequential buffer hits, redirects, delay slots, wait states and fetch errors. Check every legal subword offset, physical write bytes and untouched neighbors, signed loads, misalignment faults, TAS locking, and UBC observations. Verify initial PC/SP, TRAPA/IRQ stack bytes and RTE against explicit expected values. Toggle the input during a stalled transaction and reset the same core into the other mode, with distinguishable vectors and code. In quad simulation, reset a worker independently and check shared raw bytes, TAS and mailbox exchange. In UDI simulation, upload, enter, inspect context and return in each mode. [Core reset tests](../spinal/src/test/scala/j2/core/J2ResetPluginSpec.scala) · [Atomic bus tests](../spinal/src/test/scala/j2/core/J2AtomicBusSpec.scala) · [UDI tests](../spinal/src/test/scala/j2/core/udi/J2UdiSpec.scala)

   Run the existing BE suites and VHDL-reference comparison. Use byte-addressed expectations and separately built executables as the LE oracle. Run boot ROM to XIP and uploaded RAM code on Tang and Wukong simulations with matching straps and images, including real APB subword side effects and SDRAM/DDR execution. Compare timing and resource use for fixed BE, fixed LE and a selectable build before board sign-off. [Development and validation targets](development.md)

## Implementation and qualification

The core and board build interfaces are documented in [CPU architecture](cpu-architecture.md#bus-contracts)
and [development](development.md#toolchain). The standalone core uses a reset-sampled input.
The board builds default to a constant big-endian strap.

The same Verilated core passed the CPU test ROM, RTE and interrupt programs in
both modes. Directed simulations checked the physical bytes of signed loads and
stores, a strap change during a stalled read, and a local reset into an image of
the opposite byte order. UDI tests uploaded both monitors and checked context
save/restore, injected instructions and an operand-value watchpoint. Tang and
Wukong booted their matching XIP and UART-uploaded images. The quad simulations
exercised independent worker reset, TAS, shared DDR and mailbox delivery, with
all three CoreMark worker CRCs checked by CPU0 in both builds.

The verification core was synthesized, placed and routed out of context with Vivado 2025.2
for the Wukong Artix-7 `xc7a100tfgg676-2`. All three runs used the same RTL, default
implementation directives and a 15.625 ns clock. The source was the `J2Core.v`
emitted by `make spinal-microcode-verif`, with only `io_littleEndian` tied
low or high for the fixed cases. The verification configuration includes
debug outputs and event injection. The slack values cover internal clocked paths.

| Mode input | Slice LUTs | Slice registers | BRAM tiles | DSPs | Worst setup slack |
| --- | ---: | ---: | ---: | ---: | ---: |
| Fixed big-endian | 4,645 | 3,330 | 2 | 5 | +0.466 ns |
| Fixed little-endian | 4,637 | 3,330 | 2 | 5 | +0.659 ns |
| Selectable | 4,706 | 3,331 | 2 | 5 | +0.300 ns |

The VHDL reference passes the RTE program. Its CPU test ROM enters the fail loop
on the saturated MAC.L case with MACH:MACL initially `0007ffff:ffffffff`
and both operands equal to one. The test expects MACH to become zero. The same reference
simulator reproduces this with clean firmware builds from `762e884` using both
GCC 16.2.0 and the previous GCC 13.3.0.

### Tang Primer hardware

On 2026-11-29, the same EG4S20 board ran separately strapped 32 MHz builds.
A block-ROM probe stored the native word `0x11223344` in SRAM and printed
four byte loads in increasing address order. Each production bitstream then
booted its matching SH-2 application from the Winbond W25Q80 after a fresh
volatile JTAG download. The UART logs contain all 15 XIP regression markers,
including APB4 subword accesses, SDRAM, interrupts, SRAM/SDRAM atomics and
instruction fetch, MAC saturation, and exception entry and return.

| Core strap | SRAM bytes at increasing addresses | XIP reboot | SoC setup slack | SoC hold slack |
| --- | --- | --- | ---: | ---: |
| Big-endian | `11 22 33 44` | Pass | +3.349 ns | +0.093 ns |
| Little-endian | `44 33 22 11` | Pass | +3.953 ns | +0.093 ns |

Immediately after JTAG configuration, the flash initially returned JEDEC ID
`ffffff` on this board. The Tang boot ROM retries an empty or failed ID read
for one CMT0 period (1.05 s at 32 MHz). Both production builds identified the
flash as `ef4014` and passed quad-XIP qualification. The Tang Dynasty flow
finishes each volatile download with its configuration-DONE scan, which leaves
the TAP in BYPASS/idle. The UART then continues at 19,200 baud after the
programmer exits.
The byte probes, UART transcripts, image hashes and sector backup are under
`build/bi-endian-hardware/`.

To repeat the XIP checks, set `TD_HOME` and run
`make BOARD=tang-primer J2_ENDIAN=big isa-hw`, then repeat with
`J2_ENDIAN=little`. Each run replaces the application flash sector with its
matching image and boots it twice.
