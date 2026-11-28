# Wukong Ethernet bring-up plan

[Wukong board](wukong-v1.md) · [APB4](apb.md) · [AHB memory paths](ahb-memory.md)

Status: architecture proposal, 2026-11-21. No Ethernet RTL or firmware has been
added. The separate LED cleanup removes the heartbeat counter and calibration
indicator, holding both active-low user LEDs off.

## Hardware findings

The local QMTECH schematic, PDF page 5, shows an **RTL8211EG**, a 25 MHz
crystal, and an HR911130A magnetics/RJ45 connector. The FPGA interface is
**8-bit GMII at 3.3 V**, not RGMII. Straps select PHY address **1** and advertise
all speeds. The RXDLY/TXDLY strap annotations describe RGMII delay controls;
they are not a basis for adding a 2 ns GMII clock shift.

| Signal | FPGA pin(s), low bit first | Direction at FPGA |
|---|---|---|
| MDC / MDIO | H2 / H1 | Output / bidirectional |
| PHY reset, active low | R1 | Output |
| GTX_CLK | U1 | Output, 125 MHz at Gigabit |
| TXCLK | M2 | Input, 25/2.5 MHz for 100/10 Mbps |
| TX_EN / TX_ER | T2 / J1 | Output |
| TXD[7:0] | R2 P1 N2 N1 M1 L2 K2 K1 | Output |
| RXCLK | P4 | Input |
| RX_DV / RX_ER | L3 / U5 | Input |
| RXD[7:0] | M4 N3 N4 P3 R3 T3 T4 T5 | Input |
| COL / CRS | U4 / U2 | Input |

The schematic's MDIO net label sits near MDC; the actual connections are
H2 to PHY pin 53 (MDC), H1 to pin 54 (MDIO). The LiteX platform independently
matches this pin map; none of these pins overlap the current board XDC.
The PHY's `INTB` and optional `CLK125` output are not
connected to FPGA pins. Therefore poll link status and generate the transmit
reference clock inside the FPGA. PHY-driven strap pins must stay inputs during
reset. The RJ45's PHY-controlled LEDs are separate from the two disabled user LEDs.

The Realtek datasheet specifies at least **10 ms reset assertion**, followed by
**30 ms settling before MDIO access**. Start MDC at 1 MHz, below its 2.5 MHz
limit. Read registers 2/3 at address 1 and check the RTL8211E family ID
`0x001cc915`, masking the revision nibble. Scan addresses only for diagnosis if
the expected address does not respond. BMSR link status is latched-low: read it
twice, or use the vendor real-time status register.

## Recommended architecture

First support **1000BASE-T full duplex with auto-negotiation**, a 1500-byte MTU,
and CPU-accessible packet buffers. Restrict advertisement to implemented modes:
Gigabit full duplex, without pause/EEE features we cannot honor. Keep
auto-negotiation enabled for Gigabit master/slave resolution. Do not start the
MAC merely because link is up: check resolved speed and duplex.

This establishes physical and packet correctness with modest traffic. A
72 MHz CPU using APB programmed I/O is not expected to sustain Gigabit traffic.
Add DMA only after measuring this working baseline.

```mermaid
flowchart LR
  CPU["J2Core D-bus<br/>72 MHz"] --> AHB["Existing AHB5 matrix / peripheral BIU"]
  AHB --> APB["Existing AHB5-to-APB4 bridge / matrix"]
  APB --> ETH["J2Ethernet control + packet ports"]
  ETH --> MDIO["Clause 22 MDIO / PHY reset"]
  MDIO --> PHY["RTL8211EG<br/>GMII, PHY address 1"]
  ETH <--> BUF["Complete-packet TX/RX buffers<br/>clock-domain crossings"]
  BUF <--> MAC["Spinal MacEth datapath"]
  MAC <--> IO["Wukong GMII adapter<br/>registered Xilinx I/O"]
  IO <--> PHY
  PHY <--> RJ["RJ45"]
  ETH --> INTC["Existing private INTC"]
  CLK["Dedicated Ethernet MMCM<br/>50 MHz to 125 MHz"] --> IO
  PHY --> RXCLK["RXCLK receive domain"]
  RXCLK --> MAC
```

Keep reusable MAC/control logic in `j2.periph`, Xilinx pad/clock-forwarding
primitives in `j2.vendor.xilinx`, and physical pins, clock domains and interrupt
wiring in `j2.board.wukong_v1`. Extend only `J2WukongSoc`; Tang's peripheral set
and the CPU remain unchanged. Propose a SoC parameter `ethernetBase=0x40005000`
with a 4 KiB APB window, after checking overlap, and append `ETH` to Wukong's
`interruptSources`. Define the matching address and interrupt in the Wukong firmware header. Register offsets remain a design decision for the implementation stage.

Use a dedicated Ethernet MMCM, preserving the current SoC and DDR clock blocks.
A 1 GHz VCO divided by eight gives 125 MHz from the 50 MHz oscillator. This would
use four of the six MMCMs including MIG's internal one. Receive logic runs from
the PHY's RXCLK, asynchronous to the locally generated transmit clock even at
the same nominal frequency. Cross packets and status explicitly into 72 MHz.

Use registered I/O and an ODDR-based forwarded GTX clock. Establish the launch
edge/phase from the datasheet and routed timing, not from RGMII examples. At
Gigabit the PHY requires TX setup/hold of 2/0 ns and provides RX setup/hold of
2.5/0.5 ns. Account for board skew in input/output delays and constrain the
forwarded clock. Apply CDC exceptions only to audited synchronizers/FIFOs;
do not hide GMII I/O timing with broad false paths. Handle stopped/changing
RXCLK and link loss without blocking the APB control interface.

## What can be reused from SpinalHDL 1.14.2

The pinned source package contains `MacEth`, packet buffers with separate
clock domains, CRC/preamble/padding blocks, and `MacTxInterFrame`. Reuse these
behind a project-owned APB4 wrapper rather than importing the BMB wrapper.
Begin with equal 32-bit host widths, 8-bit PHY widths, and configurable 4 KiB
RX and TX buffers. These sizes fit multiple ordinary frames; confirm BRAM
inference and actual overhead during elaboration.

Source review identified integration details that need explicit tests:

- `Gmii.scala` uses XOR-encoded control and a two-phase clock representation.
  Do not wire it directly to this board's separate GMII enable/error pins.
- Add `MacTxInterFrame` at the physical TX boundary; it is not inside `MacEth`.
- Packet lengths in the built-in buffers are **bits**, and payload words stream
  their low byte first. RX CRC checking forwards the FCS bytes.
- `driveFrom` converts bus writes into a flow; do not rely on it to prevent
  writes being lost when TX is full. `Mdio` is a pin bundle, not a controller.
- The current MAC does not implement collision retry; advertise full duplex only.

Define the software packet API in bytes, excluding preamble/SFD and FCS.
The wrapper/driver must consume and remove RX FCS, supply TX length in the
required internal units, and translate packet-word order explicitly for the
SH-2 big-endian software interface. Keep the MAC's optional aligners disabled
initially. Specify partial final words and padding before writing the driver.
Add an explicit accepted-frame length policy; CRC validity alone does not
reject runts or oversize frames. Use promiscuous reception only for the initial
isolated-link diagnostic, then add destination-address filtering.

Packet data ports use 32-bit software accesses. Reject partial-strobe TX writes;
APB4 has no read-width signal, so do not claim it can reject narrow RX reads.
Pop or push once per completed APB access. Empty RX/full TX accesses must return
a defined error rather than hang the peripheral bus or silently lose data.
Control registers honor PSTRB. Publish a packet only after it is complete and
accepted; overflow or a CRC/PHY error drops the whole frame and updates status.
GMII RX cannot be backpressured. Keep error/overflow reporting and recovery
working even when software stops draining packets.

Use a masked level interrupt for RX availability, plus latched TX/error events
with defined acknowledgement behavior. Route it through the existing INTC.
PHY link changes are detected by software polling because INTB is unconnected.

## Bring-up stages and acceptance criteria

1. **PHY management and constraints.** Add the GMII/MDIO pin bundle, safe reset
   defaults, Clause 22 MDIO controller and a small diagnostic XIP application.
   Keep packet TX disabled. Verify reset duration, MDIO turnaround, missing-PHY
   timeout, ID, register read/write and link/speed/duplex with cable unplugged
   and plugged into a known Gigabit peer. Do this in application firmware;
   BootROM keeps its current UART/XIP responsibility.

2. **Clocking and packet datapath.** Add the 125 MHz clock, registered GMII
   adapter, complete-frame buffers and MAC blocks. Use simulation to check
   preamble/SFD, minimum padding, FCS, 96-bit inter-frame gap, byte order and
   non-word-aligned lengths. Inject bad CRC, RX_ER, truncated/oversize frames,
   overflow, reset during a frame and clock/link loss. Check independent RX/TX
   clock phases and rate tolerance, and that TX never underruns mid-frame.
   Hardware gate: timing/CDC/DRC pass, then documented PHY loopback with known
   frames and exact payload comparison.

3. **External traffic with polling.** Use a dedicated peer and packet capture
   to verify broadcast/unicast transmit and receive, then ARP and ICMP echo
   with a locally administered MAC and static IP. Start with paced traffic,
   test lengths around word boundaries and the MTU, and inspect error/drop
   counters. Host captures alone do not prove FCS correctness because NICs
   commonly remove it; use the simulated checker and PHY/MAC error counters.

4. **Interrupt-driven firmware and robustness.** Enable the MAC interrupt,
   drain multiple packets per service and bound ISR work. Test simultaneous
   TX/RX, unplug/replug, autonegotiation restart, overflow recovery and repeated
   reset while the ISA/CMT/SCIF tests still pass. Record packet rates, loss and
   CPU cost. Do not equate a Gigabit link with Gigabit software throughput.

5. **Performance and additional modes.** If measurements justify it, add a
   separate AHB5 DMA manager with descriptor ownership, bounded DDR access and
   completion ordering, plus arbitration tests against CPU traffic. Do not
   route DMA through APB. Qualify DDR-bridge bandwidth before promising line
   rate. Add 100/10 Mbps MII conversion and PHY-sourced TX clocks separately;
   speed changes require flushing frames and controlled clock switching.

The first implementation milestone should be stage 1: reliable PHY reset,
identification and resolved link status, reported over the existing UART.
The Spinal Gigabit architecture above remains the baseline; Ethernet Lite and
TEMAC are vendor alternatives evaluated below. No MAC selection has been
finalized. Implementation should begin after this plan is reviewed.

## Stage 1 breakdown: PHY management

The original proposal calls for a **new project-owned `J2MdioMaster`**, a small
Clause 22 serial engine with an APB4 management wrapper. It does not assume an
existing SpinalHDL MDIO controller: `Mdio` in the pinned library is only the
pin bundle. Keep the engine independent of APB and of the eventual packet MAC,
with command/response interfaces carrying PHY address, register address,
operation and 16-bit data. Clause 45 framing is outside this milestone.

If Ethernet Lite or TEMAC is selected instead, use its integrated MDIO master.
Do not build two masters for the same pins. Either choice moves the AXI bridge
and required vendor core clock/reset work into stage 1, even while packet
transmission remains disabled. TEMAC's control interface can stay at 72 MHz;
Ethernet Lite needs the separate AXI domain discussed below for 100 Mbps.

1. **Pins and reset.** Add MDC H2, MDIO H1 through `XilinxIoBuf`, and PHY reset
   R1 to the Wukong top and constraints. Keep packet transmit enable/error low
   and PHY-driven signals as inputs. Implement the 10 ms reset pulse and 30 ms
   settling interval for both initial and requested PHY resets. Block management
   commands until ready. The standalone controller needs only the existing
   72 MHz clock; no 125 MHz clock or packet datapath is required yet.

2. **Serial engine.** Generate a 1 MHz MDC with a clock enable, 36 SoC cycles
   per half-period, rather than clocking internal logic from MDC. Send the full
   32-bit preamble, Clause 22 start/opcode, five-bit PHY/register addresses,
   turnaround and 16-bit data, MSB first, followed by at least one idle bit.
   Release MDIO during read turnaround/data and idle. Account for PHY output
   delay and input synchronization when choosing the read sampling point.
   Capture the entire command at acceptance. Finish in bounded time even if
   the PHY is absent; reset aborts the operation and releases the line.

3. **APB4 control.** Expose PHY reset/ready, MDC divider, command, write/read
   data, busy, completion and missing read-turnaround status. Final register
   offsets will be specified before RTL. Complete APB accesses promptly and
   let software poll completion; do not stall APB for a serial transaction.
   Honor PSTRB and apply command side effects once per completed access.
   Reject a new command while busy without changing the active operation.
   Reserved bits read zero. A read's missing turnaround zero is detectable;
   **Clause 22 writes have no PHY acknowledgement**, so verify them by readback.

4. **Diagnostic application.** Keep BootROM unchanged. Add an XIP application
   with bounded MDIO polling, initially a 1 ms transaction timeout. Check PHY
   address 1, ID registers 2/3 and the revision-masked family ID. Print control,
   advertisement, partner ability and resolved speed/duplex over SCIF. Test a
   documented writable advertisement field with save/write/readback/restore.
   Read latched-low link status twice. Distinguish a missing PHY, a valid PHY
   with no cable, and auto-negotiation still in progress; link negotiation gets
   a separate timeout measured in seconds. Poll link changes because INTB is
   not connected to the FPGA. No INTC source is needed at this stage.

5. **Simulation gate.** Use a behavioral Clause 22 PHY to check bit order,
   preamble, turnaround ownership, back-to-back commands, idle interval and
   the specified maximum MDIO output delay. Cover absent PHY, legitimate
   `0xffff` read data, busy-command rejection, partial APB writes and reset in
   mid-frame. Check that APB activity cannot issue duplicate commands and that
   management continues with the packet clocks stopped.

6. **Hardware gate.** Load a volatile Wukong bitstream and run the diagnostic.
   Require repeatable ID/readback after reset, correct cable unplug/replug
   reporting, and no hang when link is absent. Record reset/MDC timing with
   available instrumentation and run the boot/ISA regression. Packet loopback,
   ARP and ping belong to later stages; reading an ID does not validate a MAC.

## Xilinx AXI Ethernet Lite alternative

Vivado 2025.2 includes `xilinx.com:ip:axi_ethernetlite:3.0`. Its optional MDIO
master, packet buffers, interrupts and internal loopback would replace part of
our custom peripheral work. It supports **10/100 Mbps MII only**, not Gigabit
GMII. Ping-pong mode provides two 2 KiB buffers in each direction; this remains
a CPU-driven packet interface rather than a DMA engine.
[PG135 features](https://docs.amd.com/r/en-US/pg135-axi-ethernetlite/Features)

The board's GMII wiring can carry MII at 10/100 Mbps: use TXD/RXD[3:0], the PHY's
TXCLK at M2 and RXCLK at P4. The PHY supplies 25 MHz at 100 Mbps or 2.5 MHz at
10 Mbps. No local GTX_CLK at 125 MHz is required for this option. Configure the
PHY to advertise only supported full-duplex modes and disable its Gigabit
advertisement before restarting auto-negotiation; configuring the MAC alone
does not configure the PHY. This is a datasheet-based integration assessment,
not an already validated Ethernet Lite implementation on Wukong.

The significant clock constraint is that PG135 specifies an AXI clock at least
four times the MII TX/RX clock. Therefore **100 Mbps requires at least 100 MHz
on the MAC's AXI interface**. Our SoC can remain at 72 MHz, but needs a separate
100 MHz MAC/AXI domain and a clock-domain crossing. A 72 MHz AXI clock meets
this ratio for 10 Mbps only. The installed IP GUI's lower minimum-frequency
check is not evidence that 72 MHz meets the 100 Mbps requirement.
[PG135 user parameters](https://docs.amd.com/r/en-US/pg135-axi-ethernetlite/User-Parameters)

For a polling prototype, the proposed integration is:

```mermaid
flowchart LR
  APB["Existing APB4 matrix<br/>72 MHz"] --> BR["New APB4 to AXI4-Lite bridge<br/>with transaction CDC"]
  BR --> EL["AXI Ethernet Lite<br/>100 MHz AXI clock"]
  EL --> MDIO["Integrated MDIO master"]
  MDIO --> PHY["RTL8211EG<br/>10/100 full duplex"]
  EL <--> MII["4-bit MII<br/>PHY TXCLK / RXCLK"]
  MII <--> PHY
  EL --> IRQ["Synchronized interrupt<br/>Wukong INTC input"]
```

Additional integration requirements:

- **Bus adapter:** the project has no APB4-to-AXI4-Lite bridge today. Preserve
  ordering across the clock boundary, handle independent AXI AW/W handshakes,
  map PSTRB to WSTRB and AXI error responses to PSLVERR, and test reset during
  an access. An AXI-to-APB bridge has the wrong direction. Test numerical
  registers and packet byte order explicitly with the SH-2 software interface.
- **Address space:** ping-pong buffers and control registers extend through
  offset `0x1ffc`, requiring an 8 KiB window. Replace the custom design's
  proposed 4 KiB mapping with an aligned region, provisionally
  `ethernetBase=0x40006000`, size `0x2000`, subject to overlap validation.
  [PG135 register space](https://docs.amd.com/r/en-US/pg135-axi-ethernetlite/Register-Space)
- **MDIO:** enable `C_INCLUDE_MDIO`. The address/write/read/control registers
  are at `0x7e4/0x7e8/0x7ec/0x7f0`. Control bit 3 enables MDIO and bit 0
  starts a transaction/remains set while busy. There is no separate missing
  PHY acknowledgement flag, so completion alone does not establish PHY
  presence; retain timeout, ID validation and write-readback checks.
  [PG135 MDIO sequence](https://docs.amd.com/r/en-US/pg135-axi-ethernetlite/Management-Data-Input/Output-MDIO-Master-Interface),
  [MDIO control](https://docs.amd.com/r/en-US/pg135-axi-ethernetlite/MDIO-Control-Register-MDIOCTRL)
- **Reset:** the IP's PHY reset output directly follows its AXI reset; it
  does not implement the RTL8211EG's 10 ms plus 30 ms timing. Provide board
  reset sequencing and obey the IP's post-reset clock requirements. Avoid
  waiting for PHY-sourced MII clocks before releasing the PHY from reset.
  [PG135 resets](https://docs.amd.com/r/en-US/pg135-axi-ethernetlite/Resets)
- **Verification:** the installed implementation is VHDL and cannot simply
  enter the current Verilator-only SoC test flow. Use XSim for tests with the
  actual vendor IP; a behavioral register model can cover firmware and bus
  integration in the native simulator, but cannot validate the vendor MAC.
  Keep the generated IP and wrapper under the Xilinx vendor/build flow.

Ethernet Lite is a reasonable choice if **100 Mbps is the intended first MAC**:
use its integrated MDIO and ping-pong buffers, full-duplex operation and AXI4-Lite.
It reduces MAC development but adds bus conversion, CDC and vendor simulation
work. It cannot become a Gigabit MAC through parameter changes. For the
proposed Gigabit path, retain the standalone APB4 MDIO controller and qualify
the Spinal packet datapath separately. Do not instantiate Ethernet Lite solely
to obtain MDIO while planning to replace its MAC immediately afterward.

## Xilinx Tri-Mode Ethernet MAC alternative

The installed Vivado 2025.2 catalog contains
`xilinx.com:ip:tri_mode_ethernet_mac:9.0`. TEMAC supports 10/100/1000 Mbps with
a GMII/MII interface, making it a candidate for the board's RTL8211EG without
changing the physical interface to RGMII or adding a PCS/SGMII core. Start
with Gigabit full duplex; tri-speed hardware can be selected while leaving
10/100 advertisement disabled until those modes are validated.
[PG051](https://docs.amd.com/r/en-US/pg051-tri-mode-eth-mac)

TEMAC differs from Ethernet Lite in how the CPU reaches packet data:

- **Control:** an optional AXI4-Lite management interface provides MAC
  configuration, statistics, filtering and MDIO access. Select this interface
  and enable MDIO; add an APB4-to-AXI4-Lite bridge in the 72 MHz domain.
  [Management interface](https://docs.amd.com/r/en-US/pg051-tri-mode-eth-mac/Management-Interface)
- **Packets:** TX and RX use byte-wide AXI4-Stream interfaces. TEMAC does not
  provide Ethernet Lite's CPU-addressable ping-pong packet memory or a DMA
  engine. Its example design supplies TX/RX FIFO wrappers, which are useful
  references but still require a project packet-storage/software interface.
  [Example FIFOs](https://docs.amd.com/r/en-US/pg051-tri-mode-eth-mac/10-100-1000-Mbps-Ethernet-FIFO)
- **Receive handling:** the raw RX stream has no `tready`; it cannot wait for
  the CPU. `tuser` marks a frame error at the end of the frame. Buffer complete
  frames across the clock boundary, discard bad/overflowed frames, and publish
  only accepted packets. Generate software RX-available/TX-complete interrupts
  from our packet wrapper; the MAC's control interrupt is not a replacement
  for packet-buffer ownership and notification.
  [RX signals](https://docs.amd.com/r/en-US/pg051-tri-mode-eth-mac/Receiver-Interface)

Proposed integration, if TEMAC is selected:

```mermaid
flowchart LR
  APB["APB4 matrix<br/>72 MHz"] --> BR["APB4 to AXI4-Lite<br/>72 MHz"]
  BR --> CTRL["TEMAC control + MDIO"]
  APB <--> PKT["Project packet buffers / status<br/>32-bit CPU port"]
  PKT <--> CDC["Complete-frame storage / CDC<br/>8-bit AXI4-Stream"]
  CDC <--> MAC["TEMAC datapath<br/>TX / RX clock domains"]
  CTRL --> MAC
  CTRL --> PHY["RTL8211EG"]
  MAC <--> GMII["Generated GMII I/O wrapper"]
  GMII <--> PHY
  PKT --> IRQ["Wukong INTC"]
```

### Clocking, MDIO and validation

PG051 permits **10–300 MHz on `s_axi_aclk`**, so 72 MHz is within the documented
range; Ethernet Lite's four-times-MII-clock rule does not apply to TEMAC's
management interface. Gigabit operation needs a local 125 MHz `gtx_clk` and
the PHY's independent 125 MHz receive clock. The GMII wrapper also needs an
IDELAYCTRL reference; use 200 MHz. A separate Ethernet MMCM can generate
125/200 MHz from 50 MHz with a 1 GHz VCO and divisors 8/5, preserving the SoC
and DDR MMCMs. Timing closure remains an implementation acceptance criterion.
[Clock requirements](https://docs.amd.com/r/en-US/pg051-tri-mode-eth-mac/Clock-Frequencies)

Prefer the generated GMII wrapper and its I/O primitives rather than adding a
second set of pad registers around it. Adapt its XDC to the actual Wukong pins
and RTL8211EG timing. Include the vendor shared logic or explicitly instantiate
and constrain IDELAYCTRL; do not accidentally associate Ethernet delays with
MIG's delay-control group. Review placement, delay groups and reset sequencing
in the combined design.
[7-series I/O delay requirements](https://docs.amd.com/r/en-US/pg051-tri-mode-eth-mac/7-Series-Devices)

TEMAC MDIO uses setup/control/write/read registers at
`0x500/0x504/0x508/0x50c`. Program a nonzero MDC divider before enabling MDIO;
target 1 MHz initially. Poll ready with a software timeout and verify the PHY
ID/readback. These registers do not expose a separate missing-PHY acknowledgement
flag. Keep the board's PHY reset pulse and settling interval outside the MAC.
The TEMAC register map and our packet window need a new combined address-map
review; Ethernet Lite's 8 KiB layout is not applicable.
[MDIO registers](https://docs.amd.com/r/en-US/pg051-tri-mode-eth-mac/MDIO-Configuration-Registers),
[MDIO clock setup](https://docs.amd.com/r/en-US/pg051-tri-mode-eth-mac/Accessing-PHY-Configuration-Registers-through-MDIO-Using-the-Management-Interface)

Keep a vendor wrapper under `j2.vendor.xilinx`, with packet storage, the CPU
interface and packet interrupt policy reusable outside that wrapper. Use XSim
with the actual generated core to validate the adapter and frame behavior.
A behavioral TEMAC substitute can support the native Verilator regression,
but is not evidence that the real IP integration works. First validate MDIO,
then the vendor example's packet generator/checker adapted to Wukong, then
connect CPU packet buffers. Exercise RX overflow/error discard, TX underflow
prevention, clock-domain crossings, reset and link-speed changes before adding
DMA. No local IP generation, synthesis, resource measurement or hardware
validation of TEMAC has been performed in this research step.

### Licensing and selection

AMD documents TEMAC as a purchased-license core; evaluation/hardware-timeout
licenses may be available. The installed metadata names the
`tri_mode_eth_mac` license feature. This review confirms IP availability, not
the presence of a full license on this machine. Confirm usable license status
before choosing it as the permanent MAC; an evaluation run alone is not an
unrestricted hardware qualification.
[TEMAC licensing](https://docs.amd.com/r/en-US/pg051-tri-mode-eth-mac/Licensing-and-Ordering)

Do not confuse bare TEMAC (PG051) with the AXI Ethernet Subsystem (PG138).
The latter adds integration/features around TEMAC, including optional checksum
offload and PHY-side options. It is another possible integration layer, not
a CPU packet-memory interface equivalent to Ethernet Lite. For our existing
AHB5/APB4 SoC and external GMII PHY, start by evaluating bare TEMAC plus our
packet wrapper; a full AXI subsystem/DMA path would need a separate design.
[AXI Ethernet Subsystem overview](https://docs.amd.com/r/en-US/pg138-axi-ethernet/Introduction),
[subsystem interfaces](https://docs.amd.com/r/en-US/pg138-axi-ethernet/Functional-Description)

## MAC comparison and revised recommendation

| Property | Spinal `MacEth` approach | AXI Ethernet Lite | TEMAC |
|---|---|---|---|
| Initial link target | 1000 Mbps full duplex | 100 Mbps full duplex | 1000 Mbps full duplex |
| Wukong PHY interface | Project GMII adapter | MII on lower four GMII pins | Vendor GMII/MII wrapper |
| MDIO | New `J2MdioMaster` | Integrated | Integrated, with AXI4-Lite management |
| CPU control | Native APB4 wrapper | AXI4-Lite bridge + CDC | AXI4-Lite bridge at 72 MHz |
| Packet storage | Qualify/adapt Spinal buffers | Integrated ping-pong buffers | Add project buffers; example FIFOs available |
| Additional clocks | 125 MHz TX; independent RX | 100 MHz AXI for 100 Mbps; PHY MII clocks | 125 MHz TX, independent RX, 200 MHz delay reference |
| Main remaining work | MAC integration/correctness, GMII timing, software API | AXI/CDC bridge, MII timing, driver | Packet wrapper/CDC, AXI bridge, GMII constraints, driver |
| Real MAC simulation | Native Spinal/Verilator flow | Vendor simulator | Vendor simulator |
| Vendor IP license | No TEMAC license dependency | Included with Vivado | Full TEMAC license required |
| Portability | Reusable across vendors with board adapters | Xilinx-specific MAC | Xilinx-specific MAC; packet wrapper remains reusable |

Ethernet Lite's no-additional-cost status is documented separately in
[PG135 licensing](https://docs.amd.com/r/en-US/pg135-axi-ethernetlite/Licensing-and-Ordering).
Resource counts cannot yet be compared fairly: generate the selected options
and measure the complete wrappers, buffers and clocks on the same FPGA.

**TEMAC is the preferred vendor-IP candidate for Gigabit on Wukong, conditional
on a suitable license.** It addresses more of the MAC/GMII implementation than
the Spinal baseline while preserving Gigabit, but packet buffering remains our
responsibility. Keep Spinal as the portable option and Ethernet Lite as the
100 Mbps option with integrated packet memory. If TEMAC is chosen, stage 1
uses its MDIO and a 72 MHz APB4-to-AXI4-Lite bridge instead of implementing a
standalone MDIO engine. The diagnostic application's PHY checks remain the same.

## Sources

- Local board schematic: `../Wukong/qmtech-xc7a100t-ddr3-wukong-board-v01.pdf`,
  PDF page 5. Local reference ZIP contains DDR examples, not an Ethernet MAC.
- [Realtek RTL8211E/RTL8211EG datasheet, revision 1.6](https://files.pine64.org/doc/datasheet/pine64/rtl8211e%28g%29-vb%28vl%29-cg_datasheet_1.6.pdf):
  sections 6.4, 6.6, 7.10, 7.16, 8.4 and 10.6. The document is authored by
  Realtek and mirrored by Pine64.
- [SpinalHDL 1.14.2 source package](https://repo.maven.apache.org/maven2/com/github/spinalhdl/spinalhdl-lib_2.13/1.14.2/spinalhdl-lib_2.13-1.14.2-sources.jar):
  `spinal/lib/com/eth/{Mac,Gmii,Phy,MacRx,MacTx,BmbMacEth}.scala`.
- [LiteX Wukong platform](https://github.com/litex-hub/litex-boards/blob/master/litex_boards/platforms/qmtech_wukong.py)
  and [target](https://github.com/litex-hub/litex-boards/blob/master/litex_boards/targets/qmtech_wukong.py):
  independent pin-map and GMII integration reference, not code to substitute
  for the project's AHB5/APB4 architecture.

Downloaded source snapshots, schematic rendering and extracted text are kept
under `build/ethernet-research/` for this review.
