package j2.board.wukong_v1_quad

import j2.board.wukong_v1.{J2Wukong, J2WukongSocBase}
import j2.bus.{J2AddressMap, J2ReadCacheConfig, J2Ahb, J2Apb, J2Biu}
import j2.bus.ahb5._
import j2.bus.apb.Apb4Matrix
import j2.core.{J2CoreConfig, J2Core}
import j2.periph._
import spinal.core._
import spinal.lib._
import spinal.lib.bus.misc.SizeMapping
import spinal.lib.io.TriStateArray
import scala.language.postfixOps

object J2WukongQuadSoc {
  val clockHz: Int                = 64000000
  val sramBytes: Int              = 32768
  val memoryBase: BigInt          = J2Wukong.ddrBase
  val memoryBytes: BigInt         = J2Wukong.ddrBytes
  val xipBase: BigInt             = 0x10000000L
  val xipBytes: BigInt            = 1 << 20
  val flashOffset: BigInt         = 0
  val scifFifoDepth: Int          = 4
  val scifBase: BigInt            = 0x40001000L
  val spiControlBase: BigInt      = 0x40002000L
  val cmtBase: BigInt             = 0x40003000L
  val xipCacheControlBase: BigInt = 0x40004000L
  val interruptSources: Seq[String] = Seq(
    "CMT0",
    "CMT1",
    "SCIF_ERI",
    "SCIF_RXI",
    "SCIF_TXI",
    "SCIF_BRI",
    "PIO",
    "IPC"
  )
  val xipCache: J2ReadCacheConfig = J2ReadCacheConfig(
    cacheBytes  = 4096,
    ways        = 2,
    lineBytes   = 32,
    baseAddress = xipBase,
    rangeBytes  = xipBytes
  )
  val coreCount: Int          = 4
  val ipcBase: BigInt         = 0x40008000L
  val coreControlBase: BigInt = 0x40009000L
  val ipcFifoDepth: Int       = 4
}

/** Four independent CPUs sharing Wukong memories and a board-owned peripheral domain. */
final class J2WukongQuadSoc(
    romHex: String,
    littleEndian: Boolean,
    ipcBase: BigInt = J2WukongQuadSoc.ipcBase,
    coreControlBase: BigInt = J2WukongQuadSoc.coreControlBase,
    ipcFifoDepth: Int = J2WukongQuadSoc.ipcFifoDepth
) extends J2WukongSocBase {
  private val romMapping    = SizeMapping(0x00000000L, 0x00008000L)
  private val sramMapping   = SizeMapping(0x00008000L, J2WukongQuadSoc.sramBytes)
  private val flashMapping  = SizeMapping(J2WukongQuadSoc.xipBase, J2WukongQuadSoc.xipBytes)
  private val memoryMapping = SizeMapping(J2WukongQuadSoc.memoryBase, J2WukongQuadSoc.memoryBytes)
  private val apbMappings = Seq(
    SizeMapping(J2AddressMap.pioBase, 0x1000), // GPIO
    SizeMapping(J2WukongQuadSoc.scifBase, 0x1000),
    SizeMapping(J2WukongQuadSoc.spiControlBase, 0x1000), // Application flash control
    SizeMapping(J2WukongQuadSoc.cmtBase, 0x1000),
    SizeMapping(J2WukongQuadSoc.xipCacheControlBase, 0x1000), // XIP cache control
    SizeMapping(ipcBase, 0x1000),
    SizeMapping(coreControlBase, 0x1000)
  )
  for (mapping <- apbMappings)
    require(
      mapping.base % 4096 == 0 && J2AddressMap.externalIpContains(mapping.base, mapping.size),
      "board peripherals must be 4 KiB aligned within external IP space"
    )
  require(!SizeMapping.verifyOverlapping(apbMappings), "board peripheral windows overlap")
  // One BIU owns this board's peripheral domain; unmapped APB addresses fault.
  private val peripheralStart   = apbMappings.map(_.base).min
  private val peripheralEnd     = apbMappings.map(m => m.base + m.size).max
  private val peripheralMapping = SizeMapping(peripheralStart, peripheralEnd - peripheralStart)

  private val control = new J2CoreControl(J2WukongQuadSoc.coreCount)
  private val ipc     = new J2Mailbox(J2WukongQuadSoc.coreCount, ipcFifoDepth)
  // Core reset plugins own local reset sequencing; shared fabric/peripherals retain system reset.
  val cpus: IndexedSeq[J2Core] = (0 until J2WukongQuadSoc.coreCount).map { core =>
    val cpu = new J2Core(
      J2CoreConfig(
        exposeDebug         = false,
        interruptCount      = J2WukongQuadSoc.interruptSources.size,
        instructionMasterId = core * 2,
        dataMasterId        = core * 2 + 1,
        coreId              = core,
        coreCount           = J2WukongQuadSoc.coreCount
      )
    )
    cpu.setName(s"cpu$core")
    cpu.io.littleEndian := Bool(littleEndian)
    cpu.io.resetVector := (if (core == 0) { U(0, 32 bits) }
                           else { control.io.resetVector(core) })
    cpu.io.resetRequest := control.io.resetRequest(core)
    cpu
  }
  private val managerCount = cpus.size * 2
  require(
    cpus
      .flatMap(c => Seq(c.config.instructionMasterId, c.config.dataMasterId))
      .distinct
      .size == managerCount
  )
  private val rom   = new J2Rom(romHex)
  private val sram  = new J2Sram(J2WukongQuadSoc.sramBytes)
  private val uart  = new J2SCIF(J2WukongQuadSoc.scifFifoDepth)
  private val cmt   = new J2CMT
  private val pio   = new J2PIO
  private val flash = new J2CachedSpiFlash(J2WukongQuadSoc.xipCache, J2WukongQuadSoc.flashOffset)
  private val matrix = new Ahb5RoutingMatrix(
    J2Ahb.config,
    managerCount = managerCount,
    mappings     = Seq(romMapping, sramMapping, flashMapping, memoryMapping, peripheralMapping),
    connections =
      (0 until managerCount).map(i => if (i % 2 == 0) Set(0, 1, 2, 3) else Set(0, 1, 2, 3, 4))
  )
  for ((cpu, core) <- cpus.zipWithIndex) {
    matrix.io.managers(core * 2) <> cpu.io.ibus
    matrix.io.managers(core * 2 + 1) <> cpu.io.dbus
  }
  private val memories = Seq(
    "romBiu" -> rom.io.bus,
    "sramBiu" -> sram.io.bus,
    "xipBiu" -> flash.io.bus,
    "externalMemoryBiu" -> io.memory
  )
  for (((name, port), index) <- memories.zipWithIndex) {
    val biu = new J2Biu(J2Ahb.config, managerCount)
    biu.setName(name)
    biu.io.managers <> matrix.io.destinations(index)
    biu.io.subordinate <> port
  }
  private val peripheralBiu = new J2Biu(J2Ahb.config, managerCount)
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

  J2Apb.connect(peripheralBus.io.outputs(5), ipc.io.bus)
  J2Apb.connect(peripheralBus.io.outputs(6), control.io.bus)

  // Shared requests reach every private INTC; software enables only the sources it owns.
  // Properties define their firmware-visible order. IPC remains local to each FIFO bank.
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
    J2WukongQuadSoc.interruptSources.toSet == interruptSignals.keySet + "IPC",
    "board interruptSources must name every connected request exactly once"
  )
  for ((cpu, core) <- cpus.zipWithIndex) {
    for ((name, index) <- J2WukongQuadSoc.interruptSources.zipWithIndex)
      cpu.io.interrupts(index) := (if (name == "IPC") { ipc.io.interrupt(core) }
                                   else { interruptSignals(name) })
    cpu.io.nmi := True
  }
  uart.io.uart.rxd := io.uartRx
  io.uartTx        := uart.io.uart.txd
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
