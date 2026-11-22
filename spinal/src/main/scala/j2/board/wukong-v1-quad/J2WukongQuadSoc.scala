package j2.board.wukong_v1_quad

import j2.board.wukong_v1.J2WukongSocBase

import j2.bus.{J2Ahb, J2Apb, J2Biu, J2ReadCacheConfig}
import j2.bus.ahb5._
import j2.bus.apb.Apb4Matrix
import j2.core.{J2CoreConfig, J2Core}
import j2.periph._
import j2.soc.J2SocConfig
import spinal.core._
import spinal.lib._
import spinal.lib.bus.misc.SizeMapping
import spinal.lib.io.TriStateArray

/** Four independent CPUs sharing Wukong memories and a board-owned peripheral domain. */
final class J2WukongQuadSoc(
    config: J2SocConfig,
    ipcBase: BigInt = 0xff008000L,
    coreControlBase: BigInt = 0xff009000L,
    ipcFifoDepth: Int = 4
) extends J2WukongSocBase {
  private val romMapping    = SizeMapping(0x00000000L, 0x00008000L)
  private val sramMapping   = SizeMapping(0x00008000L, config.sramBytes)
  private val flashMapping  = SizeMapping(config.xipBase, config.xipBytes)
  private val memoryMapping = SizeMapping(config.memoryBase, config.memoryBytes)
  private val apbMappings = Seq(
    SizeMapping(0xff000000L, 0x1000), // GPIO
    SizeMapping(config.scifBase, 0x1000),
    SizeMapping(config.spiControlBase, 0x1000), // Application flash control
    SizeMapping(config.cmtBase, 0x1000),
    SizeMapping(config.xipCacheControlBase, 0x1000), // XIP cache control
    SizeMapping(ipcBase, 0x1000),
    SizeMapping(coreControlBase, 0x1000)
  )
  for (mapping <- apbMappings) {
    require(
      mapping.base % 4096 == 0 && mapping.base >= 0 && mapping.base + mapping.size <= (BigInt(
        1
      ) << 32)
    )
    require(mapping.base + mapping.size <= 0xffffe000L || mapping.base >= 0xfffff000L)
  }
  require(!SizeMapping.verifyOverlapping(apbMappings), "board peripheral windows overlap")
  // One BIU owns this board's peripheral domain; unmapped APB addresses fault.
  private val peripheralStart   = apbMappings.map(_.base).min
  private val peripheralEnd     = apbMappings.map(m => m.base + m.size).max
  private val peripheralMapping = SizeMapping(peripheralStart, peripheralEnd - peripheralStart)

  private val control     = new J2CoreControl(4)
  private val ipc         = new J2Mailbox(4, ipcFifoDepth)
  private val parentClock = ClockDomain.current
  // Reset only after I/D responses drain and TAS releases its reservation.
  // No shared fabric/peripheral register is in a worker reset domain.
  val cpus = (0 until 4).map { core =>
    val held     = Reg(Bool()) init (core != 0)
    val draining = RegInit(False)
    if (core == 0) {
      held     := False
      draining := False
    }
    // Keep the large reset fanout local to each CPU and synchronize release.
    val localReset =
      ResetCtrl.asyncAssertSyncDeassert(parentClock.isResetActive || held, parentClock)
    localReset.setName(s"cpuReset$core")
    val cpuClock = parentClock.copy(reset = localReset)
    val cpu = cpuClock(
      new J2Core(
        J2CoreConfig(
          exposeDebug         = false,
          interruptCount      = config.interruptSources.size,
          instructionMasterId = core * 2,
          dataMasterId        = core * 2 + 1,
          resetControl        = true,
          coreId              = core,
          coreCount           = 4
        )
      )
    )
    cpu.setName(s"cpu$core")
    cpu.io.resetVector  := control.io.resetVector(core)
    cpu.io.resetRequest := control.io.resetRequest(core) || draining
    if (core != 0) {
      when(held) {
        when(!control.io.resetRequest(core))(held := False)
      }.otherwise {
        when(control.io.resetRequest(core))(draining := True)
        when(cpu.io.resetReady) {
          held     := True
          draining := False
        }
      }
    }
    cpu
  }
  require(
    cpus.flatMap(c => Seq(c.config.instructionMasterId, c.config.dataMasterId)).distinct.size == 8
  )
  private val rom  = new J2Rom(config.romHex)
  private val sram = new J2Sram(config.sramBytes)
  private val uart = new J2SCIF(config.scifFifoDepth)
  private val cmt  = new J2CMT
  private val pio  = new J2PIO
  private val flash = new J2CachedSpiFlash(
    J2ReadCacheConfig(
      cacheBytes  = 4096,
      lineBytes   = 32,
      baseAddress = config.xipBase,
      rangeBytes  = config.xipBytes
    ),
    config.flashOffset
  )
  private val matrix = new Ahb5RoutingMatrix(
    J2Ahb.config,
    managerCount = 8,
    mappings     = Seq(romMapping, sramMapping, flashMapping, memoryMapping, peripheralMapping),
    connections  = (0 until 8).map(i => if (i % 2 == 0) Set(0, 1, 2, 3) else Set(0, 1, 2, 3, 4))
  )
  for ((cpu, core) <- cpus.zipWithIndex) {
    matrix.io.managers(core * 2) <> cpu.io.ibus
    matrix.io.managers(core * 2 + 1) <> cpu.io.dbus
  }
  private val memoryPorts = Seq(rom.io.bus, sram.io.bus, flash.io.bus, io.memory)
  for (index <- memoryPorts.indices)
    if (index == 1 || index == 3) {
      val biu = new J2Biu(J2Ahb.config, 8)
      biu.setName(s"memoryBiu_$index")
      biu.io.managers <> matrix.io.destinations(index)
      biu.io.subordinate <> memoryPorts(index)
    } else {
      val arbiter = new Ahb5SubordinateArbiter(J2Ahb.config, 8)
      arbiter.setName(s"memoryArbiter_$index")
      arbiter.io.managers <> matrix.io.destinations(index)
      arbiter.io.subordinate <> memoryPorts(index)
    }
  private val peripheralBiu = new J2Biu(J2Ahb.config, 8)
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

  J2Apb.connect(peripheralBus.io.outputs(5), ipc.io.bus)
  J2Apb.connect(peripheralBus.io.outputs(6), control.io.bus)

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
    config.interruptSources.toSet == interruptSignals.keySet + "IPC",
    "board interruptSources must name every connected request exactly once"
  )
  for ((cpu, core) <- cpus.zipWithIndex) {
    for ((name, index) <- config.interruptSources.zipWithIndex)
      cpu.io.interrupts(index) := (if (name == "IPC") ipc.io.interrupt(core)
                                   else if (core == 0) interruptSignals(name)
                                   else False)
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
