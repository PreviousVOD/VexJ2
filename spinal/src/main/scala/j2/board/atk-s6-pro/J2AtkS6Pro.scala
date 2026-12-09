package j2.board.atk_s6_pro

import j2.vendor.xilinx.XilinxIoBuf
import spinal.core._
import spinal.lib.BufferCC
import scala.language.postfixOps

final private class AtkSystemReset extends BlackBox {
  setDefinitionName("atk_system_reset")
  val clk: Bool     = in Bool ()
  val reset_n: Bool = in Bool ()
  val locked: Bool  = in Bool ()
  val reset: Bool   = out Bool ()
}

final class J2AtkS6Pro(romHex: String, littleEndian: Boolean, clockHz: Int, udiEnabled: Boolean = false) extends Component {
  setDefinitionName("j2_atk_s6_pro")
  val sys_clk: Bool   = in Bool ()
  val sys_rst_n: Bool = in Bool ()
  val uart_rxd: Bool  = in Bool ()
  val uart_txd: Bool  = out Bool ()
  val led: Bits       = out Bits (3 bits)

  val flash_cs_n: Bool = out Bool ()
  val flash_clk: Bool  = out Bool ()
  val flash_dq: Bits   = inout(Analog(Bits(4 bits)))
  val iic1_scl: Bool   = inout(Analog(Bool()))
  val iic1_sda: Bool   = inout(Analog(Bool()))

  val mcb3: AtkDdrPins = new AtkDdrPins
  private val ddr      = new AtkMcb
  ddr.mcb3 <> mcb3
  ddr.c3_sys_clk   := sys_clk
  ddr.c3_sys_rst_i := !sys_rst_n
  private val socClock  = Bool()
  private val socLocked = Bool()
  if (clockHz == AtkSocDcm.referenceHz) {
    socClock  := ddr.c3_clk0
    socLocked := !ddr.c3_rst0
  } else {
    val dcm = new AtkSocDcm(clockHz)
    dcm.CLKIN     := ddr.c3_clk0
    dcm.RST       := ddr.c3_rst0
    dcm.FREEZEDCM := False
    dcm.PROGCLK   := False
    dcm.PROGDATA  := False
    dcm.PROGEN    := False
    val buf = new AtkClockBuffer
    buf.I     := dcm.CLKFX
    socClock  := buf.O
    socLocked := !ddr.c3_rst0 && dcm.LOCKED
  }
  private val controller = new AtkSystemReset
  controller.clk     := socClock
  controller.reset_n := sys_rst_n
  controller.locked  := socLocked
  private val soc = new ClockingArea(ClockDomain(socClock, controller.reset)) {
    private val platform   = new J2AtkS6ProSoc(romHex, littleEndian, udiEnabled)
    private val calibrated = BufferCC(ddr.c3_calib_done, init = False)
    private val memory     = new AtkMcbPort(ddr, calibrated)
    memory.endpoint.io.ahb <> platform.io.memory

    platform.io.uartRx    := uart_rxd
    uart_txd              := platform.io.uartTx
    led                   := (platform.io.gpio.write & platform.io.gpio.writeEnable).resize(3)
    platform.io.gpio.read := calibrated ## B(0, 27 bits) ## platform.io.spiCs ## led

    XilinxIoBuf.connect(new XilinxIoBuf, platform.io.i2c, 0, iic1_scl)
    XilinxIoBuf.connect(new XilinxIoBuf, platform.io.i2c, 1, iic1_sda)

    // Spartan-6 CCLK (R11) is a user I/O after configuration.
    flash_cs_n := platform.io.spiCs
    flash_clk  := platform.io.spiClk
    for (bit <- 0 until 4) {
      val pad = new XilinxIoBuf
      XilinxIoBuf.connect(pad, platform.io.spiData, bit, flash_dq(bit))
    }
  }
}
