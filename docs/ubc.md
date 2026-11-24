# ASE memory and SH-2A break controllers

Every core implements these private, non-cacheable PPB regions. The entire PPB
is executable, including register leaves; unmapped addresses still fault locally.

| Region | Base | Size |
|---|---:|---:|
| ASE break controller | `0xE0000200` | 256 bytes |
| Application UBC | `0xE0000300` | 256 bytes |
| ASE RAM | `0xE0010000` | 4 KiB |

The two controller banks have independent configuration, BRCR and match flags.
This follows the SH-2A choice confirmed from XsSight and supersedes the proposed
shared seven-channel controller. Application software owns its two full channels;
ASE owns two full channels, one step channel and seven simple PC channels.
Both banks are ordinary software-accessible PPB peripherals; no privilege filter
separates their register access.

## Source and compatibility boundary

[7206.cpu](../../J2_Ref/SuperH_DebugSpec/SW/XsSight/CPU/7206.cpu) and
[7269.cpu](../../J2_Ref/SuperH_DebugSpec/SW/XsSight/CPU/7269.cpu) place ASE PCB
controls at `0xFFFC08C0`, enables at `0xFFFC08CC`, and status at `0xFFFC08F0`.
The corresponding [7206.XSP](../../J2_Ref/SuperH_DebugSpec/SW/XsSight/CPU/7206.XSP)
places application BRCR at `0xFFFC04C0`. `BRK_USER` in a `.cpu` file means a
debugger-available breakpoint channel, not necessarily an application UBC channel.
SH-2F profiles such as 7125F do share BRCR; that is a different layout.

J2 relocates the SH-2A channelized offsets and implements a documented subset.
Most registers use aligned 32-bit accesses. Application BBR0/BBR1 also support
the documented 16-bit accesses at +0xA0/+0xB0. In a 32-bit access, the BBR value
occupies bits 31:16 because the bus is BE32; the lower halfword is reserved.
ASE BBR uses the recovered word-access convention with its value in bits 15:0.
Byte accesses and halfword accesses elsewhere in the register banks fault.
Unsupported fields read zero and ignore writes. The complete register header is
generated from the RTL definitions in `J2UbcRegisters` and `J2Ppb`:

```
cd spinal
../tools/local/bin/sbt -batch 'runMain j2.core.ubc.GenerateUbcHeader ../sw/include/j2_ubc_regs.h'
```

## Register map

Offsets are relative to the selected bank. All implemented registers reset to
zero. Reserved words read zero and ignore writes. APB byte strobes preserve
unselected bytes; an empty write has no effect.

| Offset | Register | Application bank | ASE bank |
|---|---|---|---|
| `0x10*n + 0` | BAR | n=0,1 | n=0..9 |
| `0x10*n + 4` | BAMR | n=0,1 | n=0,1,2 |
| `0x10*n + 8` | BDR | n=0,1 | n=0,1 |
| `0x10*n + 0xC` | BDMR | n=0,1 | n=0,1 |
| `0xA0`, `0xB0` | BBR0, BBR1 | Native 16-bit; upper half of word | Word access, low 16 bits |
| `0xC0` | BRCR | PCB and match flags | PCB only |
| `0xCC` | ASE enable | Reserved | Bits 0..9 arm channels 0..9 |
| `0xF0` | ASE match status | Reserved | Flags listed below |

BAR is the match address; a one in BAMR ignores the corresponding address bit.
For data transfers, address bits below the transfer width are also ignored.
Instruction matching compares the logical halfword PC, including instructions
served by the fetch buffer. An odd BAR with BAMR=0 cannot match an instruction.
Simple channels 3..9 have exact PC comparison only. Channel 2 also has BAMR.

BBR supports these logical 16-bit fields on full channels (shift by
`J2_USER_UBC_BBR_WORD_SHIFT` for an application-bank word access):

| Bits | Meaning |
|---|---|
| 13 | Application UBID: 1 suppresses requests, while comparison flags remain active; reserved in ASE |
| 12 | DBE: include BDR/BDMR data comparison |
| 7:6 | CD: 01 or 11 selects CPU C-bus; 00 or 10 produces no comparisons |
| 5:4 | ID: bit 4 instruction, bit 5 operand data; zero disables comparison |
| 3:2 | RW: bit 2 read, bit 3 write; zero disables comparison |
| 1:0 | SZ: 00 any operand size, 01 byte, 10 halfword, 11 word |

Instruction comparison requires DBE=0 and ignores operand size. Data comparison
with DBE=1 requires an explicit size. Operand data is the addressed byte or
halfword replicated across the 32-bit value, or the full word. A one in BDMR
ignores that data bit. DMA, I-bus observation, sequencing and trigger-pin control
are not implemented. Unsupported I-bus-only conditions never match.

Application BRCR PCB0/PCB1 use bits 5/6 (`0x20`, `0x40`). Its C-bus match flags
use bits 15/14 (`0x8000`, `0x4000`), for instruction and operand comparisons.
The I-bus flags at bits 13/12 remain reserved. Full application channels request
on a qualified match unless BBR.UBID is set.

ASE BRCR PCB0/PCB1/PCB2 use bits 5/6/7 (`0x20`, `0x40`, `0x80`). Simple channels
always select before-execution notification. ASE enables are independent of the
comparison flags: disarmed channels can still record a match.

| ASE channel | Implemented status mask at `+0xF0` |
|---|---:|
| 0, full | `0x00000020` |
| 1, full | `0x00000010` |
| 2, step | `0x00008000` |
| 3..9, simple | `0x00004000` through `0x00000100` |

For full ASE channels, the recovered aggregate masks are `0x000C00A0` and
`0x00030050`. J2 defines one logical match bit within each mask, as above; it does
not invent meanings for the remaining undocumented subflags. Those subflags and
monitor-control bits remain reserved. The implemented status mask is `0xFF30`.

All flags are sticky W0C: write zero to clear, one to preserve. Respect PSTRB;
a hardware match on the clearing clock wins. PCB changes and flag clearing share
the application BRCR, so software must preserve PCB fields when clearing flags.
Park unused ASE PC channels on odd BAR values and clear old flags before running.

## RAM and reset

ASE RAM is a slave on the core-private APB4 matrix. It supports
naturally aligned byte, halfword and word data transfers with BE32 lanes, and
word instruction fetches. The address decoder checks the full 4 KiB window before
truncation. Misaligned or unsupported-width transfers return AHB ERROR.

The APB slave reads synchronous block RAM during SETUP and applies byte write
strobes on ACCESS completion. Each core has independent storage. FPGA configuration
initializes it to zero; core/system reset clears transaction state but does not
clear RAM contents. Each local core reset clears both UBC banks and their flags.
System reset invalidates the UDI image-valid flag independently of the retained
RAM contents.

## Implemented observation and remaining execution control

`J2UbcPlugin` observes qualified instruction admission and successful CPU operand
completion before private/external routing. Fetch faults, illegal instructions,
misaligned/failed data accesses, reset vectors and exception-entry transactions
do not create successful corresponding observations. Reads use addressed BE32
lanes, while writes use replicated source data.

With UDI enabled and a completed TAP monitor upload, an armed ASE before-execution PC
match enters the monitor through the handler pointer at ASE RAM +0x24. The core
compares the offered application PC before admitting the instruction and drains
older operations. The saved PC identifies the unexecuted instruction. For a
delay-slot hit, the branch and slot complete together and the saved PC identifies
the resolved destination. All matching channels record their sticky flags.
Comparison is suppressed throughout monitor execution. The loader's image-valid
bit only records completion of the upload. Direct CPU writes to ASE RAM do not
set it. The entry sequencer checks the handler and stack pointers on entry.

The monitor reports hardware stops as `0x42524B04`. SuperH OpenOCD uses
`-hbc sh2a 0xE0000200` and clears CCMFR after recognizing the hardware
breakpoint. Remove a breakpoint at the saved PC before resuming to execute
that instruction. Post-execution and operand matches still record status.
Single-step, watchpoint stops and application user-break exception delivery
remain open.

The [OpenOCD breakpoint regression](../sw/ase/test-hw-breakpoints.cfg) runs a
loop in application SRAM at `0x9000`, arms BAR3 through BAR9 on consecutive ADD
instructions, and checks the saved PC and accumulator at every stop. After
testing it restores the SRAM words and application context and resumes.

[The controller plan](ase-ubc-plan.md) describes the required precise execution
integration. [The UDI plan](udi-debug-plan.md) covers transport and monitor work.

See [UDI TAP and ASE entry](udi.md) for the optional debug transport, ASE vector header,
saved-context registers and single-core Tang build.
