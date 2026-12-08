package j2.board.tang_primer_25k

import j2.bus.{J2AddressMap, J2Ahb, J2Apb, J2Biu}
import j2.bus.ahb5.{Ahb5, Ahb5RoutingMatrix, Ahb5ToApb4Bridge}
import j2.bus.apb.Apb4Matrix
import j2.core.{J2Core, J2CoreConfig}
import j2.periph.{J2CMT, J2CachedSpiFlash, J2I2C, J2PIO, J2Rom, J2SCIF, J2Sram}
import j2.soc.J2SocConfig
import spinal.core._
import spinal.lib._
import spinal.lib.bus.misc.SizeMapping
import spinal.lib.io.TriStateArray

/** Single-core SoC for the Primer 25K Dock. The board wrapper supplies the SDRAM backend and pads. */
final class J2TangPrimer25KSoc(config: J2SocConfig) extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val memory: Ahb5           = master(J2Ahb.subordinate())
    val uartRx: Bool           = in Bool ()
    val uartTx: Bool           = out Bool ()
    val gpio: TriStateArray    = master(TriStateArray(32))
    val i2c: TriStateArray     = master(TriStateArray(2)) // SCL, SDA
    val spiCs: Bool            = out Bool ()
    val spiClk: Bool           = out Bool ()
    val spiData: TriStateArray = master(TriStateArray(4))
  }

  private val cpu = new J2Core(J2CoreConfig(exposeDebug = false, interruptCount = config.interruptSources.size))
  cpu.io.littleEndian := Bool(config.littleEndian)
  cpu.io.resetRequest := False
  cpu.io.resetVector  := 0
  cpu.io.nmi          := True

  private val rom   = new J2Rom(config.romHex)
  private val sram  = new J2Sram(config.sramBytes)
  private val uart  = new J2SCIF(config.scifFifoDepth)
  private val cmt   = new J2CMT
  private val i2c   = new J2I2C
  private val pio   = new J2PIO
  private val flash = new J2CachedSpiFlash(config.xipCache, config.flashOffset)

  private val memories = Seq(
    (SizeMapping(0, 0x8000), rom.io.bus, "romBiu"),
    (SizeMapping(0x8000, config.sramBytes), sram.io.bus, "sramBiu"),
    (SizeMapping(config.xipBase, config.xipBytes), flash.io.bus, "xipBiu"),
    (SizeMapping(config.memoryBase, config.memoryBytes), io.memory, "externalMemoryBiu")
  )
  private val peripherals = Seq(
    J2AddressMap.pioBase       -> pio.io.bus,
    config.scifBase            -> uart.io.bus,
    config.spiControlBase      -> flash.io.control,
    config.cmtBase             -> cmt.io.bus,
    config.xipCacheControlBase -> flash.io.cacheControl,
    J2TangPrimer25K.i2cBase    -> i2c.io.bus
  )
  private val apbMappings       = peripherals.map { case (base, _) => SizeMapping(base, 0x1000) }
  private val peripheralStart   = apbMappings.map(_.base).min
  private val peripheralEnd     = apbMappings.map(m => m.base + m.size).max
  private val peripheralMapping = SizeMapping(peripheralStart, peripheralEnd - peripheralStart)

  // Instruction and data fetches can reach every memory. Only data accesses reach APB.
  private val memoryIndices = memories.indices.toSet
  private val apbIndex      = memories.size
  private val matrix = new Ahb5RoutingMatrix(
    J2Ahb.config,
    managerCount = 2,
    mappings     = memories.map(_._1) :+ peripheralMapping,
    connections  = Seq(memoryIndices, memoryIndices + apbIndex)
  )
  matrix.io.managers(0) <> cpu.io.ibus
  matrix.io.managers(1) <> cpu.io.dbus
  for (((_, port, name), index) <- memories.zipWithIndex) {
    val biu = new J2Biu(J2Ahb.config, 2)
    biu.setName(name)
    biu.io.managers <> matrix.io.destinations(index)
    biu.io.subordinate <> port
  }
  private val peripheralBiu = new J2Biu(J2Ahb.config, 2)
  peripheralBiu.io.managers <> matrix.io.destinations(apbIndex)
  private val peripheralBridge = new Ahb5ToApb4Bridge(J2Ahb.config)
  peripheralBridge.io.ahb <> peripheralBiu.io.subordinate
  private val peripheralBus = new Apb4Matrix(peripheralBridge.apbConfig, apbMappings)
  peripheralBus.io.input <> peripheralBridge.io.apb
  for (((_, port), index) <- peripherals.zipWithIndex)
    J2Apb.connect(peripheralBus.io.outputs(index), port)

  private val interruptSignals = Map(
    "CMT0"     -> cmt.io.interrupt(0),
    "CMT1"     -> cmt.io.interrupt(1),
    "SCIF_ERI" -> uart.io.interrupt(0),
    "SCIF_RXI" -> uart.io.interrupt(1),
    "SCIF_TXI" -> uart.io.interrupt(2),
    "SCIF_BRI" -> uart.io.interrupt(3),
    "PIO"      -> pio.io.interrupt,
    "I2C_TXI"  -> i2c.io.interrupt(0),
    "I2C_TEI"  -> i2c.io.interrupt(1),
    "I2C_RXI"  -> i2c.io.interrupt(2),
    "I2C_NAKI" -> i2c.io.interrupt(3),
    "I2C_STPI" -> i2c.io.interrupt(4)
  )
  require(config.interruptSources.toSet == interruptSignals.keySet, "25K interrupt map must cover all requests")
  for ((name, index) <- config.interruptSources.zipWithIndex)
    cpu.io.interrupts(index) := interruptSignals(name)

  uart.io.uart.rxd      := io.uartRx
  io.uartTx             := uart.io.uart.txd
  io.i2c.write          := 0
  io.i2c.writeEnable(0) := i2c.io.sclDriveLow
  io.i2c.writeEnable(1) := i2c.io.sdaDriveLow
  i2c.io.scl            := io.i2c.read(0)
  i2c.io.sda            := io.i2c.read(1)
  io.gpio <> pio.io.gpio
  io.spiCs  := flash.io.spi.cs
  io.spiClk := flash.io.spi.clk
  io.spiData <> flash.io.spi.data
}
