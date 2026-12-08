package j2.board.tang_primer

import j2.bus.{J2AddressMap, J2ReadCacheConfig, J2Ahb, J2Apb, J2Biu}
import j2.bus.ahb5._
import j2.bus.apb.Apb4Matrix
import j2.core.{J2CoreConfig, J2Core}
import j2.periph._
import spinal.core._
import spinal.lib._
import spinal.lib.bus.misc.SizeMapping
import spinal.lib.io.TriStateArray
import j2.core.udi.J2UdiPins

object J2TangPrimerSoc {
  val clockHz: Int                = 32000000
  val sramBytes: Int              = 32768
  val memoryBase: BigInt          = 0x80000000L
  val memoryBytes: BigInt         = 8 << 20
  val xipBase: BigInt             = 0x10000000L
  val xipBytes: BigInt            = 1 << 20
  val flashOffset: BigInt         = 0
  val scifFifoDepth: Int          = 4
  val scifBase: BigInt            = 0x40001000L
  val spiControlBase: BigInt      = 0x40002000L
  val cmtBase: BigInt             = 0x40003000L
  val xipCacheControlBase: BigInt = 0x40004000L
  val i2cBase: BigInt             = 0x40005000L
  val interruptSources: Seq[String] = Seq(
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
  )
  val xipCache: J2ReadCacheConfig = J2ReadCacheConfig(
    cacheBytes  = 4096,
    ways        = 2,
    lineBytes   = 32,
    baseAddress = xipBase,
    rangeBytes  = xipBytes
  )

  def udiIdcode(environment: Map[String, String] = sys.env): BigInt =
    environment
      .get("J2_UDI_IDCODE")
      .fold(J2CoreConfig.defaultUdiIdcode)(s => BigInt(java.lang.Long.decode(s).longValue))

  def usePll(environment: Map[String, String] = sys.env): Boolean = {
    val setting = environment.getOrElse("J2_USE_PLL", "1")
    require(setting == "0" || setting == "1", "J2_USE_PLL must be 0 or 1")
    setting == "1"
  }
}

/** Complete tang-primer SoC. Memory and peripheral composition are owned by this board. */
final class J2TangPrimerSoc(
    romHex: String,
    littleEndian: Boolean,
    udiEnabled: Boolean = false,
    udiIdcode: BigInt = J2CoreConfig.defaultUdiIdcode,
    sramBytes: Int = J2TangPrimerSoc.sramBytes,
    scifFifoDepth: Int = J2TangPrimerSoc.scifFifoDepth,
    scifBase: BigInt = J2TangPrimerSoc.scifBase,
    cmtBase: BigInt = J2TangPrimerSoc.cmtBase,
    spiControlBase: BigInt = J2TangPrimerSoc.spiControlBase,
    xipCacheControlBase: BigInt = J2TangPrimerSoc.xipCacheControlBase,
    interruptSources: Seq[String] = J2TangPrimerSoc.interruptSources
) extends Component {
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
  private val sramMapping   = SizeMapping(0x00008000L, sramBytes)
  private val flashMapping  = SizeMapping(J2TangPrimerSoc.xipBase, J2TangPrimerSoc.xipBytes)
  private val memoryMapping = SizeMapping(J2TangPrimerSoc.memoryBase, J2TangPrimerSoc.memoryBytes)
  private val apbMappings = Seq(
    SizeMapping(J2AddressMap.pioBase, 0x1000), // GPIO
    SizeMapping(scifBase, 0x1000),
    SizeMapping(spiControlBase, 0x1000), // Application flash control
    SizeMapping(cmtBase, 0x1000),
    SizeMapping(xipCacheControlBase, 0x1000), // XIP cache control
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
      interruptCount = interruptSources.size,
      udiEnabled     = udiEnabled,
      udiIdcode      = udiIdcode
    )
  )
  if (udiEnabled) cpu.io.udi <> io.udi
  cpu.io.littleEndian := Bool(littleEndian)
  cpu.io.resetRequest := False
  cpu.io.resetVector  := 0
  private val rom   = new J2Rom(romHex)
  private val sram  = new J2Sram(sramBytes)
  private val uart  = new J2SCIF(scifFifoDepth)
  private val cmt   = new J2CMT
  private val i2c   = new J2I2C
  private val pio   = new J2PIO
  private val flash = new J2CachedSpiFlash(J2TangPrimerSoc.xipCache, J2TangPrimerSoc.flashOffset)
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
  private val peripheralBridge = new Ahb5ToApb4Bridge(J2Ahb.config)
  peripheralBridge.io.ahb <> peripheralBiu.io.subordinate
  private val peripheralBus = new Apb4Matrix(peripheralBridge.apbConfig, apbMappings)
  peripheralBus.io.input <> peripheralBridge.io.apb
  J2Apb.connect(peripheralBus.io.outputs(0), pio.io.bus)
  J2Apb.connect(peripheralBus.io.outputs(1), uart.io.bus)
  J2Apb.connect(peripheralBus.io.outputs(2), flash.io.control)
  J2Apb.connect(peripheralBus.io.outputs(3), cmt.io.bus)
  J2Apb.connect(peripheralBus.io.outputs(4), flash.io.cacheControl)
  J2Apb.connect(peripheralBus.io.outputs(5), i2c.io.bus)

  // Connect the physical requests in firmware-visible vector order.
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
    interruptSources.size == interruptSignals.size && interruptSources.toSet == interruptSignals.keySet,
    "board interruptSources must name every connected request exactly once"
  )
  for ((name, index) <- interruptSources.zipWithIndex)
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
