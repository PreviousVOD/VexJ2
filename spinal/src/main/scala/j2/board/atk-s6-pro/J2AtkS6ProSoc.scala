package j2.board.atk_s6_pro

import j2.bus.{J2AddressMap, J2Ahb, J2Apb, J2Biu}
import j2.bus.ahb5.{Ahb5, Ahb5SubordinateDecoder, Ahb5ToApb4Bridge}
import j2.bus.apb.Apb4Matrix
import j2.core.{J2Core, J2CoreConfig}
import j2.periph.{J2CMT, J2CachedSpiFlash, J2I2C, J2PIO, J2Rom, J2SCIF, J2Sram}
import j2.soc.J2SocConfig
import spinal.core._
import spinal.lib._
import spinal.lib.bus.misc.SizeMapping
import spinal.lib.io.TriStateArray

/** ATK-S6-PRO CPU, memories and peripherals. The board wrapper supplies the DDR3 endpoint. */
final class J2AtkS6ProSoc(config: J2SocConfig) extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val memory: Ahb5           = master(J2Ahb.subordinate())
    val uartRx: Bool           = in Bool ()
    val uartTx: Bool           = out Bool ()
    val spiCs: Bool            = out Bool ()
    val spiClk: Bool           = out Bool ()
    val spiData: TriStateArray = master(TriStateArray(4))
    val i2c: TriStateArray     = master(TriStateArray(2)) // SCL, SDA
    val gpio: TriStateArray    = master(TriStateArray(32))
  }

  private val cpu = new J2Core(J2CoreConfig(exposeDebug = false, interruptCount = config.interruptSources.size))
  cpu.io.resetVector  := 0
  cpu.io.resetRequest := False
  cpu.io.littleEndian := Bool(config.littleEndian)
  cpu.io.nmi          := True

  private val biu = new J2Biu(J2Ahb.config, 2)
  J2Ahb.connect(cpu.io.ibus, biu.io.managers(0))
  J2Ahb.connect(cpu.io.dbus, biu.io.managers(1))

  private val decoder = new Ahb5SubordinateDecoder(
    J2Ahb.config,
    Seq(
      SizeMapping(0, 0x8000),
      SizeMapping(0x8000, config.sramBytes),
      SizeMapping(J2AddressMap.pioBase, J2AtkS6Pro.i2cBase + 4096 - J2AddressMap.pioBase),
      SizeMapping(config.memoryBase, config.memoryBytes),
      SizeMapping(config.xipBase, config.xipBytes)
    )
  )
  decoder.io.input <> biu.io.subordinate

  private val rom   = new J2Rom(config.romHex)
  private val ram   = new J2Sram(config.sramBytes)
  private val flash = new J2CachedSpiFlash(config.xipCache, config.flashOffset)
  flash.io.bus <> decoder.io.outputs(4)
  rom.io.bus <> decoder.io.outputs(0)
  ram.io.bus <> decoder.io.outputs(1)
  io.memory <> decoder.io.outputs(3)

  private val bridge = new Ahb5ToApb4Bridge(J2Ahb.config)
  bridge.io.ahb <> decoder.io.outputs(2)
  private val pio  = new J2PIO
  private val uart = new J2SCIF(config.scifFifoDepth)
  private val cmt  = new J2CMT
  private val i2c  = new J2I2C
  private val apb  = new Apb4Matrix(
    bridge.apbConfig,
    Seq(
      SizeMapping(J2AddressMap.pioBase, 4096),
      SizeMapping(config.scifBase, 4096),
      SizeMapping(config.cmtBase, 4096),
      SizeMapping(config.spiControlBase, 4096),
      SizeMapping(config.xipCacheControlBase, 4096),
      SizeMapping(J2AtkS6Pro.i2cBase, 4096)
    )
  )
  apb.io.input <> bridge.io.apb
  J2Apb.connect(apb.io.outputs(0), pio.io.bus)
  J2Apb.connect(apb.io.outputs(1), uart.io.bus)
  J2Apb.connect(apb.io.outputs(2), cmt.io.bus)
  J2Apb.connect(apb.io.outputs(3), flash.io.control)
  J2Apb.connect(apb.io.outputs(4), flash.io.cacheControl)
  J2Apb.connect(apb.io.outputs(5), i2c.io.bus)

  io.spiCs  := flash.io.spi.cs
  io.spiClk := flash.io.spi.clk
  io.spiData <> flash.io.spi.data
  io.i2c.write          := 0
  io.i2c.writeEnable(0) := i2c.io.sclDriveLow
  io.i2c.writeEnable(1) := i2c.io.sdaDriveLow
  i2c.io.scl            := io.i2c.read(0)
  i2c.io.sda            := io.i2c.read(1)
  cpu.io.interrupts := i2c.io.interrupt ## pio.io.interrupt ## uart.io.interrupt ## cmt.io.interrupt
  uart.io.uart.rxd  := io.uartRx
  io.uartTx         := uart.io.uart.txd
  io.gpio <> pio.io.gpio
}
