package j2.board.tang_primer_25k

import j2.bus.J2AhbMemoryEndpoint
import j2.periph.J2Reset
import spinal.core._
import scala.language.postfixOps

final private class Primer25kPll extends BlackBox {
  setDefinitionName("primer25k_pll")
  val clkin: Bool   = in Bool ()
  val mdclk: Bool   = in Bool ()
  val clkout0: Bool = out Bool ()
  val lock: Bool    = out Bool ()
}

final class J2TangPrimer25K(romHex: String, littleEndian: Boolean, clockHz: Int) extends Component {
  require(clockHz == J2TangPrimer25KSoc.clockHz || clockHz == 25000000)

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
  private val reset25k = new J2Reset
  reset25k.io.referenceClock := sys_clk
  reset25k.io.systemClock    := socClock
  reset25k.io.externalReset  := reset_button
  reset25k.io.clockLocked    := pll.lock
  private val soc = new ClockingArea(
    ClockDomain(socClock, reset25k.io.reset, frequency = FixedFrequency(clockHz Hz))
  ) {
    private val platform = new J2TangPrimer25KSoc(romHex, littleEndian)
    private val external = new J2AhbMemoryEndpoint
    private val sdram    = new Primer25kSdram
    external.io.ahb <> platform.io.memory
    sdram.port <> external.io.memory
    sdram_rank         := sdram.rank
    sdram_ras_n        := sdram.command(2)
    sdram_cas_n        := sdram.command(1)
    sdram_we_n         := sdram.command(0)
    sdram_addr         := sdram.addr
    sdram_ba           := sdram.bank
    sdram_dqm          := sdram.mask
    sdram.dq.read      := sdram_dq
    when(sdram.dq.writeEnable)(sdram_dq := sdram.dq.write)
    platform.io.uartRx := uart_rxd
    uart_txd           := platform.io.uartTx
    private val leds =
      platform.io.gpio.write(15 downto 8) & platform.io.gpio.writeEnable(15 downto 8)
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
