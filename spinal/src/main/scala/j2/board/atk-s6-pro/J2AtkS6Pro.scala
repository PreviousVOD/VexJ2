package j2.board.atk_s6_pro

import j2.bus.{J2AddressMap, J2Ahb, J2Apb, J2Biu}
import j2.bus.ahb5.{Ahb5SubordinateDecoder, Ahb5ToApb4Bridge}
import j2.bus.apb.Apb4Matrix
import j2.core.{J2Core, J2CoreConfig}
import j2.periph.{J2CMT, J2PIO, J2Rom, J2SCIF, J2Sram}
import j2.soc.J2ResetController
import spinal.core._
import spinal.lib.BufferCC
import spinal.lib.bus.misc.SizeMapping
import scala.language.postfixOps

final class J2AtkS6Pro(romHex: String, littleEndian: Boolean) extends Component {
  setDefinitionName("j2_atk_s6_pro")
  val sys_clk: Bool   = in Bool ()
  val sys_rst_n: Bool = in Bool ()
  val uart_rxd: Bool  = in Bool ()
  val uart_txd: Bool  = out Bool ()
  val led: Bits       = out Bits (4 bits)

  val mcb3: AtkDdrPins = new AtkDdrPins
  private val ddr = new AtkMcb
  ddr.mcb3 <> mcb3
  ddr.c3_sys_clk   := sys_clk
  ddr.c3_sys_rst_i := !sys_rst_n
  private val socClock = ddr.c3_clk0
  private val controller = new J2ResetController
  controller.io.referenceClock := socClock
  controller.io.systemClock    := socClock
  controller.io.resetN         := sys_rst_n
  controller.io.clockLocked    := !ddr.c3_rst0
  private val soc = new ClockingArea(ClockDomain(socClock, controller.io.reset)) {
    private val cpu = new J2Core(J2CoreConfig(exposeDebug = false, interruptCount = 7))
    cpu.io.resetVector  := 0
    cpu.io.resetRequest := False
    cpu.io.littleEndian := Bool(littleEndian)
    cpu.io.nmi          := True

    private val biu = new J2Biu(J2Ahb.config, 2)
    J2Ahb.connect(cpu.io.ibus, biu.io.managers(0))
    J2Ahb.connect(cpu.io.dbus, biu.io.managers(1))
    // 2K words per byte lane infer full 18 Kbit Spartan-6 block RAMs.
    private val sramBytes = 8192
    private val decoder = new Ahb5SubordinateDecoder(
      J2Ahb.config,
      Seq(
        SizeMapping(0, 0x8000),
        SizeMapping(0x8000, sramBytes),
        SizeMapping(J2AddressMap.pioBase, 0x4000),
        SizeMapping(0x80000000L, 0x10000000)
      )
    )
    decoder.io.input <> biu.io.subordinate
    private val rom = new J2Rom(romHex)
    private val ram = new J2Sram(sramBytes)
    rom.io.bus <> decoder.io.outputs(0)
    ram.io.bus <> decoder.io.outputs(1)
    private val calibrated = BufferCC(ddr.c3_calib_done, init = False)
    private val memory = new AtkMcbPort(ddr, calibrated)
    memory.endpoint.io.ahb <> decoder.io.outputs(3)
    private val bridge = new Ahb5ToApb4Bridge(J2Ahb.config)
    bridge.io.ahb <> decoder.io.outputs(2)
    private val pio  = new J2PIO
    private val uart = new J2SCIF(fifoDepth = 0)
    private val cmt  = new J2CMT
    private val apb  = new Apb4Matrix(
      bridge.apbConfig,
      Seq(
        SizeMapping(J2AddressMap.pioBase, 4096),
        SizeMapping(0x40001000, 4096),
        SizeMapping(0x40003000, 4096)
      )
    )
    apb.io.input <> bridge.io.apb
    J2Apb.connect(apb.io.outputs(0), pio.io.bus)
    J2Apb.connect(apb.io.outputs(1), uart.io.bus)
    J2Apb.connect(apb.io.outputs(2), cmt.io.bus)
    cpu.io.interrupts := pio.io.interrupt ## uart.io.interrupt ## cmt.io.interrupt
    uart.io.uart.rxd  := uart_rxd
    uart_txd          := uart.io.uart.txd
    led              := (pio.io.gpio.write & pio.io.gpio.writeEnable).resize(4)
    pio.io.gpio.read := calibrated ## led.resize(31)
  }
}
