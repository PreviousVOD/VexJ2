package j2.board.tang_primer

import j2.core.udi.J2UdiPins
import j2.periph.J2Reset
import spinal.core._
import spinal.lib.slave
import j2.vendor.anlogic.{Eg4IoBuf, Eg4SdramPhy}
import scala.language.postfixOps

final class J2TangPrimer(
    romHex: String,
    littleEndian: Boolean,
    clockHz: Int,
    udiIdcode: BigInt,
    forFpga: Boolean = false,
    usePll: Boolean = true,
    udiEnabled: Boolean = false,
    definitionName: String = "j2_tang_primer"
) extends Component {
  require(
    J2TangPrimerSoc.memoryBytes == 0x800000 && J2TangPrimerSoc.memoryBase % 0x800000 == 0,
    "Tang SDRAM controller uses an aligned 8 MiB window"
  )
  require(clockHz > 0)
  require(
    !forFpga || usePll || clockHz == 24000000,
    "PLL bypass runs at 24 MHz; set J2_CLOCK_HZ=24000000"
  )
  setDefinitionName(definitionName)
  val io: Io = new Io
  class Io extends Bundle {
    val udi: J2UdiPins      = if (udiEnabled) slave(J2UdiPins()) else null
    val clk24: Bool         = in Bool ()
    val rstN: Bool          = in Bool ()
    val uartRx: Bool        = in Bool ()
    val uartTx: Bool        = out Bool ()
    val rgbLed: Bits        = inout(Analog(Bits(3 bits)))
    val i2cScl: Bool        = inout(Analog(Bool()))
    val i2cSda: Bool        = inout(Analog(Bool()))
    val spiClk: Bool        = out Bool ()
    val spiCs: Bool         = out Bool ()
    val spiData: Bits       = inout(Analog(Bits(4 bits)))
    val spiDataEnable: Bits = if (!forFpga) out Bits (4 bits) else null
  }
  if (udiEnabled) {
    io.udi.setName("udi")
    io.udi.trstN.setName("udi_trst_n")
  }
  io.clk24.setName("clk24")
  io.rstN.setName("rst_n")
  io.uartRx.setName("uart_rx")
  io.uartTx.setName("uart_tx")
  io.rgbLed.setName("rgb_led")
  io.i2cScl.setName("i2c_scl")
  io.i2cSda.setName("i2c_sda")
  io.spiClk.setName("spi_clk")
  io.spiCs.setName("spi_cs")
  io.spiData.setName("spi_data")
  if (!forFpga) io.spiDataEnable.setName("spi_data_enable")
  private val clockLocked = Bool()
  private val socClock = if (forFpga && usePll) {
    val vcoHz = if (clockHz == 32000000) 384000000 else 360000000
    require(vcoHz % clockHz == 0, "J2_CLOCK_HZ must divide the PLL VCO exactly")
    val pll = new Eg4Pll(
      feedbackDivider = vcoHz / 24000000,
      outputDivider   = vcoHz / clockHz
    )
    val buffer = new Eg4Bufg
    pll.refclk   := io.clk24
    pll.reset    := False
    pll.load_reg := False
    pll.stdby    := False
    pll.fbclk    := False // Internal VCO feedback; external feedback is unused.
    pll.psclk    := False
    pll.psdown   := False
    pll.psstep   := False
    pll.psclksel := 0
    pll.dclk     := False
    pll.dcs      := False
    pll.dwe      := False
    pll.di       := 0
    pll.daddr    := 0
    buffer.i     := pll.clkc(0)
    clockLocked  := pll.extlock
    buffer.o
  } else {
    clockLocked := True
    io.clk24
  }
  private val resetController = new J2Reset
  resetController.io.referenceClock := io.clk24
  resetController.io.systemClock    := socClock
  resetController.io.externalReset  := !io.rstN
  resetController.io.clockLocked    := clockLocked
  private val socDomain = ClockDomain(
    clock     = socClock,
    reset     = resetController.io.reset,
    frequency = FixedFrequency(clockHz Hz)
  )
  private val soc   = socDomain(new J2TangPrimerSoc(romHex, littleEndian, udiEnabled, udiIdcode))
  private val sdram = socDomain(new J2Sdram)
  sdram.io.bus <> soc.io.memory
  soc.io.uartRx := io.uartRx
  io.uartTx     := soc.io.uartTx
  if (udiEnabled) soc.io.udi <> io.udi

  private val ledPads = Seq.fill(io.rgbLed.getWidth)(new Eg4IoBuf)
  for (bit <- ledPads.indices)
    Eg4IoBuf.connect(ledPads(bit), soc.io.gpio, bit, io.rgbLed(bit))
  soc.io.gpio.read(soc.io.gpio.read.high downto io.rgbLed.getWidth) := 0

  Eg4IoBuf.connect(new Eg4IoBuf, soc.io.i2c, 0, io.i2cScl)
  Eg4IoBuf.connect(new Eg4IoBuf, soc.io.i2c, 1, io.i2cSda)

  io.spiClk                      := soc.io.spiClk
  io.spiCs                       := soc.io.spiCs
  if (!forFpga) io.spiDataEnable := soc.io.spiData.writeEnable
  private val spiPads = Seq.fill(4)(new Eg4IoBuf)
  for (bit <- 0 until 4) {
    val pad = spiPads(bit)
    Eg4IoBuf.connect(pad, soc.io.spiData, bit, io.spiData(bit))
  }

  private val sdramPhy = new Eg4SdramPhy
  sdramPhy.clk   := socClock
  sdramPhy.ras_n := sdram.io.sdram.RASn
  sdramPhy.cas_n := sdram.io.sdram.CASn
  sdramPhy.we_n  := sdram.io.sdram.WEn
  sdramPhy.addr  := sdram.io.sdram.ADDR
  sdramPhy.ba    := sdram.io.sdram.BA
  sdramPhy.cs_n  := sdram.io.sdram.CSn
  sdramPhy.dm0   := sdram.io.sdram.DQM(0)
  sdramPhy.dm1   := sdram.io.sdram.DQM(1)
  sdramPhy.dm2   := sdram.io.sdram.DQM(2)
  sdramPhy.dm3   := sdram.io.sdram.DQM(3)
  sdramPhy.cke   := sdram.io.sdram.CKE
  private val sdramDq = Analog(Bits(32 bits))
  sdramPhy.dq <> sdramDq
  when(sdram.io.sdram.DQ.writeEnable(0)) {
    sdramDq := sdram.io.sdram.DQ.write
  }
  sdram.io.sdram.DQ.read := sdramDq
}
