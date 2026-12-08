package j2.board.atk_s6_pro

import j2.soc.{J2ResetController, J2SocConfig}
import j2.vendor.xilinx.XilinxIoBuf
import spinal.core._
import spinal.lib.BufferCC
import scala.language.postfixOps

object J2AtkS6Pro {
  val i2cBase: BigInt = 0x40005000L

  def config(environment: Map[String, String] = sys.env): J2SocConfig = {
    val littleEndian = J2SocConfig.littleEndian(environment)
    val buildDir     = if (littleEndian) "../build/little" else "../build"
    J2SocConfig(
      romHex           = environment.getOrElse("J2_ROM_HEX", s"$buildDir/atk-s6-pro/rom/boot.hex"),
      littleEndian     = littleEndian,
      clockHz          = environment.get("J2_CLOCK_HZ").fold(32000000)(s => Integer.decode(s).intValue),
      sramBytes        = 8192,
      memoryBytes      = 256 << 20,
      flashOffset      = 1 << 20,
      flashBytes       = 16 << 20,
      xipCacheBytes    = 2048,
      xipCacheWays     = 1,
      interruptSources = Seq("CMT0", "CMT1", "SCIF_ERI", "SCIF_RXI", "SCIF_TXI", "SCIF_BRI", "PIO",
                             "I2C_TXI", "I2C_TEI", "I2C_RXI", "I2C_NAKI", "I2C_STPI")
    )
  }
}

final class J2AtkS6Pro(config: J2SocConfig) extends Component {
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
  private val ddr = new AtkMcb
  ddr.mcb3 <> mcb3
  ddr.c3_sys_clk   := sys_clk
  ddr.c3_sys_rst_i := !sys_rst_n
  private val socClock = Bool()
  private val socLocked = Bool()
  if (config.clockHz == AtkSocDcm.referenceHz) {
    socClock  := ddr.c3_clk0
    socLocked := !ddr.c3_rst0
  } else {
    val dcm = new AtkSocDcm(config.clockHz)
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
  private val controller = new J2ResetController
  controller.io.referenceClock := ddr.c3_clk0
  controller.io.systemClock    := socClock
  controller.io.resetN         := sys_rst_n
  controller.io.clockLocked    := socLocked
  private val soc = new ClockingArea(ClockDomain(socClock, controller.io.reset)) {
    private val platform   = new J2AtkS6ProSoc(config)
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
