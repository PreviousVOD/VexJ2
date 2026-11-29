package j2.board.tang_primer

import j2.bus.{J2AddressMap, J2Ahb, J2Apb, J2Biu}
import j2.bus.ahb5._
import j2.bus.apb.Apb4Matrix
import j2.core.{J2CoreConfig, J2Core}
import j2.periph._
import j2.soc.J2SocConfig
import spinal.core._
import spinal.lib._
import spinal.lib.bus.misc.SizeMapping
import spinal.lib.io.TriStateArray
import j2.core.udi.J2UdiPins

object J2TangPrimerSoc {
  val i2cBase: BigInt = 0x40005000L

  def config(environment: Map[String, String] = sys.env): J2SocConfig = J2SocConfig(
    littleEndian = J2SocConfig.littleEndian(environment),
    clockHz      = environment.get("J2_CLOCK_HZ").fold(32000000)(s => Integer.decode(s).intValue),
    udiIdcode = environment
      .get("J2_UDI_IDCODE")
      .fold(J2CoreConfig.defaultUdiIdcode)(s => BigInt(java.lang.Long.decode(s).longValue)),
    interruptSources = Seq(
      "CMT0",
      "CMT1",
      "SCIF_ERI",
      "SCIF_RXI",
      "SCIF_TXI",
      "SCIF_BRI",
      "PIO",
      "I2C_TXI",
      "I2C_TEI",
      "I2C_RXI",
      "I2C_NAKI",
      "I2C_STPI"
    ),
    scifFifoDepth     = 4,
    xipCacheBytes     = 4096,
    xipCacheLineBytes = 32,
    xipCacheWays      = 2
  )

  def usePll(environment: Map[String, String] = sys.env): Boolean = {
    val setting = environment.getOrElse("J2_USE_PLL", "1")
    require(setting == "0" || setting == "1", "J2_USE_PLL must be 0 or 1")
    setting == "1"
  }
}

/** Complete tang-primer SoC. Memory and peripheral composition are owned by this board. */
final class J2TangPrimerSoc(config: J2SocConfig, udiEnabled: Boolean = false) extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val udi: J2UdiPins         = if (udiEnabled) slave(j2.core.udi.J2UdiPins()) else null
    val memory: Ahb5           = master(J2Ahb.subordinate())
    val uartRx: Bool           = in Bool ()
    val uartTx: Bool           = out Bool ()
    val gpio: TriStateArray    = master(TriStateArray(32))
    val i2c: TriStateArray     = master(TriStateArray(2)) // SCL at bit 0, SDA at bit 1
    val spiCs: Bool            = out Bool ()
    val spiClk: Bool           = out Bool ()
    val spiData: TriStateArray = master(TriStateArray(4))
  }
  private val romMapping    = SizeMapping(0x00000000L, 0x00008000L)
  private val sramMapping   = SizeMapping(0x00008000L, config.sramBytes)
  private val flashMapping  = SizeMapping(config.xipBase, config.xipBytes)
  private val memoryMapping = SizeMapping(config.memoryBase, config.memoryBytes)
  private val apbMappings = Seq(
    SizeMapping(J2AddressMap.pioBase, 0x1000), // GPIO
    SizeMapping(config.scifBase, 0x1000),
    SizeMapping(config.spiControlBase, 0x1000), // Application flash control
    SizeMapping(config.cmtBase, 0x1000),
    SizeMapping(config.xipCacheControlBase, 0x1000), // XIP cache control
    SizeMapping(J2TangPrimerSoc.i2cBase, 0x1000)
  )
  require(!SizeMapping.verifyOverlapping(apbMappings), "board peripheral windows overlap")
  // One BIU owns this board's peripheral domain; unmapped APB addresses fault.
  private val peripheralStart   = apbMappings.map(_.base).min
  private val peripheralEnd     = apbMappings.map(m => m.base + m.size).max
  private val peripheralMapping = SizeMapping(peripheralStart, peripheralEnd - peripheralStart)

  private val cpu = new J2Core(
    J2CoreConfig(
      exposeDebug    = false,
      interruptCount = config.interruptSources.size,
      udiEnabled     = udiEnabled,
      udiIdcode      = config.udiIdcode
    )
  )
  if (udiEnabled) cpu.io.udi <> io.udi
  cpu.io.littleEndian := Bool(config.littleEndian)
  cpu.io.resetRequest := False
  cpu.io.resetVector  := 0
  private val rom   = new J2Rom(config.romHex)
  private val sram  = new J2Sram(config.sramBytes)
  private val uart  = new J2SCIF(config.scifFifoDepth)
  private val cmt   = new J2CMT
  private val i2c   = new j2_i2c
  private val pio   = new J2PIO
  private val flash = new J2CachedSpiFlash(config.xipCache, config.flashOffset)
  private val matrix = new Ahb5RoutingMatrix(
    J2Ahb.config,
    managerCount = 2,
    mappings     = Seq(romMapping, sramMapping, flashMapping, memoryMapping, peripheralMapping),
    connections  = Seq(Set(0, 1, 2, 3), Set(0, 1, 2, 3, 4))
  )
  matrix.io.managers(0) <> cpu.io.ibus
  matrix.io.managers(1) <> cpu.io.dbus
  private val memories = Seq(
    "romBiu" -> rom.io.bus,
    "sramBiu" -> sram.io.bus,
    "xipBiu" -> flash.io.bus,
    "externalMemoryBiu" -> io.memory
  )
  for (((name, port), index) <- memories.zipWithIndex) {
    val biu = new J2Biu(J2Ahb.config, 2)
    biu.setName(name)
    biu.io.managers <> matrix.io.destinations(index)
    biu.io.subordinate <> port
  }
  private val peripheralBiu = new J2Biu(J2Ahb.config, 2)
  peripheralBiu.io.managers <> matrix.io.destinations(4)
  private val peripheralBridge = new Ahb5ToApb4Bridge(J2Ahb.config, wordInvariantBigEndian = true)
  peripheralBridge.io.ahb <> peripheralBiu.io.subordinate
  private val peripheralBus = new Apb4Matrix(peripheralBridge.apbConfig, apbMappings)
  peripheralBus.io.input <> peripheralBridge.io.apb
  J2Apb.connect(peripheralBus.io.outputs(0), pio.io.bus)
  J2Apb.connect(peripheralBus.io.outputs(1), uart.io.bus)
  J2Apb.connect(peripheralBus.io.outputs(2), flash.io.control)
  J2Apb.connect(peripheralBus.io.outputs(3), cmt.io.bus)
  J2Apb.connect(peripheralBus.io.outputs(4), flash.io.cacheControl)
  J2Apb.connect(peripheralBus.io.outputs(5), i2c.io.bus)

  // This board owns the physical requests; properties define their firmware-visible order.
  private val interruptSignals = Map(
    "CMT0" -> cmt.io.interrupt(0),
    "CMT1" -> cmt.io.interrupt(1),
    "SCIF_ERI" -> uart.io.interrupt(0),
    "SCIF_RXI" -> uart.io.interrupt(1),
    "SCIF_TXI" -> uart.io.interrupt(2),
    "SCIF_BRI" -> uart.io.interrupt(3),
    "PIO" -> pio.io.interrupt,
    "I2C_TXI" -> i2c.io.interrupt(0),
    "I2C_TEI" -> i2c.io.interrupt(1),
    "I2C_RXI" -> i2c.io.interrupt(2),
    "I2C_NAKI" -> i2c.io.interrupt(3),
    "I2C_STPI" -> i2c.io.interrupt(4)
  )
  require(
    config.interruptSources.toSet == interruptSignals.keySet,
    "board interruptSources must name every connected request exactly once"
  )
  for ((name, index) <- config.interruptSources.zipWithIndex)
    cpu.io.interrupts(index) := interruptSignals(name)
  cpu.io.nmi                 := True
  uart.io.uart.rxd           := io.uartRx
  io.uartTx                  := uart.io.uart.txd
  io.i2c.write               := 0
  io.i2c.writeEnable(0)      := i2c.io.sclDriveLow
  io.i2c.writeEnable(1)      := i2c.io.sdaDriveLow
  i2c.io.scl                 := io.i2c.read(0)
  i2c.io.sda                 := io.i2c.read(1)
  io.gpio <> pio.io.gpio
  io.spiCs  := flash.io.spi.cs
  io.spiClk := flash.io.spi.clk
  io.spiData <> flash.io.spi.data
}
