package j2.board.tang_primer_25k

import j2.bus.J2AhbMemoryEndpoint
import j2.soc.{J2ResetController, J2SocConfig}
import spinal.core._
import scala.language.postfixOps

private final class Primer25kPll extends BlackBox {
  setDefinitionName("primer25k_pll")
  val clkin: Bool   = in Bool ()
  val mdclk: Bool   = in Bool ()
  val clkout0: Bool = out Bool ()
  val lock: Bool    = out Bool ()
}

object J2TangPrimer25K {
  val defaultClockHz: Int = 32000000
  val i2cBase: BigInt     = 0x40005000L

  def config(environment: Map[String, String] = sys.env): J2SocConfig = {
    val littleEndian = J2SocConfig.littleEndian(environment)
    val buildDir     = if (littleEndian) "../build/little" else "../build"
    J2SocConfig(
      littleEndian      = littleEndian,
      romHex            = environment.getOrElse("J2_ROM_HEX", s"$buildDir/tang-primer-25k/rom/boot.hex"),
      clockHz           = environment.get("J2_CLOCK_HZ").fold(defaultClockHz)(s => Integer.decode(s).intValue),
      memoryBytes       = 64 << 20,
      flashBytes        = 8 << 20,
      flashOffset       = 1 << 20,
      scifFifoDepth     = 4,
      xipCacheBytes     = 4096,
      xipCacheLineBytes = 32,
      xipCacheWays      = 2,
      interruptSources  = Seq(
        "CMT0", "CMT1", "SCIF_ERI", "SCIF_RXI", "SCIF_TXI", "SCIF_BRI", "PIO",
        "I2C_TXI", "I2C_TEI", "I2C_RXI", "I2C_NAKI", "I2C_STPI"
      )
    )
  }
}

final class J2TangPrimer25K(config: J2SocConfig) extends Component {
  private val clockHz = config.clockHz
  require(clockHz == J2TangPrimer25K.defaultClockHz || clockHz == 25000000)

  setDefinitionName("j2_tang_primer_25k")
  val sys_clk: Bool      = in Bool ()
  val reset_button: Bool = in Bool ()
  val user_button: Bool  = in Bool ()
  val uart_rxd: Bool     = in Bool ()
  val uart_txd: Bool     = out Bool ()

  val flash_cs_n: Bool = out Bool ()
  val flash_clk: Bool  = out Bool ()
  val flash_dq: Bits   = inout(Analog(Bits(4 bits)))
  val i2c_scl: Bool    = inout(Analog(Bool()))
  val i2c_sda: Bool    = inout(Analog(Bool()))
  val pmod_led_n: Bits = out Bits (8 bits)

  val sdram_clk: Bool   = out Bool ()
  val sdram_rank: Bool  = out Bool ()
  val sdram_ras_n: Bool = out Bool ()
  val sdram_cas_n: Bool = out Bool ()
  val sdram_we_n: Bool  = out Bool ()
  val sdram_addr: Bits  = out Bits (13 bits)
  val sdram_ba: Bits    = out Bits (2 bits)
  val sdram_dqm: Bits   = out Bits (2 bits)
  val sdram_dq: Bits    = inout(Analog(Bits(16 bits)))

  private val pll = new Primer25kPll
  pll.clkin := sys_clk
  pll.mdclk := sys_clk
  private val socClock = pll.clkout0
  sdram_clk := !socClock
  private val controller = new J2ResetController
  controller.io.referenceClock := sys_clk
  controller.io.systemClock    := socClock
  controller.io.resetN         := !reset_button
  controller.io.clockLocked    := pll.lock
  private val soc = new ClockingArea(ClockDomain(socClock, controller.io.reset, frequency = FixedFrequency(clockHz Hz))) {
    private val platform = new J2TangPrimer25KSoc(config)
    private val external = new J2AhbMemoryEndpoint
    private val sdram = new Primer25kSdram
    external.io.ahb <> platform.io.memory
    sdram.port <> external.io.memory
    sdram_rank  := sdram.rank
    sdram_ras_n := sdram.command(2)
    sdram_cas_n := sdram.command(1)
    sdram_we_n  := sdram.command(0)
    sdram_addr  := sdram.addr
    sdram_ba    := sdram.bank
    sdram_dqm   := sdram.mask
    sdram.dq.read := sdram_dq
    when(sdram.dq.writeEnable)(sdram_dq := sdram.dq.write)
    platform.io.uartRx := uart_rxd
    uart_txd           := platform.io.uartTx
    private val leds = platform.io.gpio.write(15 downto 8) & platform.io.gpio.writeEnable(15 downto 8)
    pmod_led_n            := ~leds
    platform.io.gpio.read := B(0, 16 bits) ## leds ## B(0, 7 bits) ## user_button

    flash_cs_n               := platform.io.spiCs
    flash_clk                := platform.io.spiClk
    platform.io.spiData.read := flash_dq
    for (i <- 0 until 4)
      when(platform.io.spiData.writeEnable(i))(flash_dq(i) := platform.io.spiData.write(i))

    platform.io.i2c.read := i2c_sda ## i2c_scl
    when(platform.io.i2c.writeEnable(0))(i2c_scl := False)
    when(platform.io.i2c.writeEnable(1))(i2c_sda := False)
  }
}
