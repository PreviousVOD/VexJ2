package j2.board.wukong_v1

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

object J2WukongSoc {
  val config: J2SocConfig = J2SocConfig(
    littleEndian      = J2SocConfig.littleEndian(sys.env),
    clockHz           = 72000000,
    flashBytes        = 0x02000000L,
    memoryBytes       = 0x10000000L,
    interruptSources  = Seq("CMT0", "CMT1", "SCIF_ERI", "SCIF_RXI", "SCIF_TXI", "SCIF_BRI", "PIO"),
    scifFifoDepth     = 4,
    xipCacheBytes     = 8192,
    xipCacheLineBytes = 32,
    xipCacheWays      = 4
  )
}

/** Pin-facing contract shared by Wukong SoCs; composition remains board-owned. */
abstract class J2WukongSocBase extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val memory: Ahb5           = master(J2Ahb.subordinate())
    val uartRx: Bool           = in Bool ()
    val uartTx: Bool           = out Bool ()
    val gpio: TriStateArray    = master(TriStateArray(24))
    val spiCs: Bool            = out Bool ()
    val spiClk: Bool           = out Bool ()
    val spiData: TriStateArray = master(TriStateArray(4))
  }
}

/** Complete wukong-v1 SoC. Memory and peripheral composition are owned by this board. */
final class J2WukongSoc(config: J2SocConfig) extends J2WukongSocBase {
  private val romMapping    = SizeMapping(0x00000000L, 0x00008000L)
  private val sramMapping   = SizeMapping(0x00008000L, config.sramBytes)
  private val flashMapping  = SizeMapping(config.xipBase, config.xipBytes)
  private val memoryMapping = SizeMapping(config.memoryBase, config.memoryBytes)
  private val apbMappings = Seq(
    SizeMapping(J2AddressMap.pioBase, 0x1000), // GPIO
    SizeMapping(config.scifBase, 0x1000),
    SizeMapping(config.spiControlBase, 0x1000), // Application flash control
    SizeMapping(config.cmtBase, 0x1000),
    SizeMapping(config.xipCacheControlBase, 0x1000) // XIP cache control
  )
  require(!SizeMapping.verifyOverlapping(apbMappings), "board peripheral windows overlap")
  // One BIU owns this board's peripheral domain; unmapped APB addresses fault.
  private val peripheralStart   = apbMappings.map(_.base).min
  private val peripheralEnd     = apbMappings.map(m => m.base + m.size).max
  private val peripheralMapping = SizeMapping(peripheralStart, peripheralEnd - peripheralStart)

  private val cpu = new J2Core(
    J2CoreConfig(exposeDebug = false, interruptCount = config.interruptSources.size)
  )
  cpu.io.littleEndian := Bool(config.littleEndian)
  cpu.io.resetRequest := False
  cpu.io.resetVector  := 0
  private val rom   = new J2Rom(config.romHex)
  private val sram  = new J2Sram(config.sramBytes)
  private val uart  = new J2SCIF(config.scifFifoDepth)
  private val cmt   = new J2CMT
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

  // This board owns the physical requests; properties define their firmware-visible order.
  private val interruptSignals = Map(
    "CMT0" -> cmt.io.interrupt(0),
    "CMT1" -> cmt.io.interrupt(1),
    "SCIF_ERI" -> uart.io.interrupt(0),
    "SCIF_RXI" -> uart.io.interrupt(1),
    "SCIF_TXI" -> uart.io.interrupt(2),
    "SCIF_BRI" -> uart.io.interrupt(3),
    "PIO" -> pio.io.interrupt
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
  // J11 uses GPIO positions 16..23 for SF3. Preserve software numbering of
  // the other pins while exposing only the 24 GPIO pads available on this board.
  pio.io.gpio.read(23 downto 16) := 0
  for (pin <- 0 until 24) {
    val bit = if (pin < 16) pin else pin + 8
    io.gpio.write(pin)       := pio.io.gpio.write(bit)
    io.gpio.writeEnable(pin) := pio.io.gpio.writeEnable(bit)
    pio.io.gpio.read(bit)    := io.gpio.read(pin)
  }
  io.spiCs  := flash.io.spi.cs
  io.spiClk := flash.io.spi.clk
  io.spiData <> flash.io.spi.data
}
