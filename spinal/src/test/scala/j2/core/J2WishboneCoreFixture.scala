package j2.core

import j2.bus._
import spinal.core._
import spinal.lib._
import spinal.lib.misc.plugin.FiberPlugin
import spinal.lib.bus.wishbone.Wishbone
import scala.language.postfixOps

// Preserve legacy architectural test drivers while exercising the native AHB CPU through
// protocol adapters. Production tops instantiate J2Core directly.
final class J2WishboneCoreIo(config: J2CoreConfig, exposeInterrupts: Boolean = false)
    extends Bundle {
  val ibus: Wishbone          = master(J2Wishbone())
  val dbus: Wishbone          = master(J2Wishbone())
  val interrupts: Bits        = if (exposeInterrupts) in Bits (config.interruptCount bits) else null
  val nmi: Bool               = if (exposeInterrupts) in Bool () else null
  val event: Stream[J2Event]  = slave(Stream(new J2Event))
  val eventAck: Bool          = out Bool ()
  val pc: UInt                = if (config.exposeDebug) out UInt (32 bits) else null
  val sr: UInt                = if (config.exposeDebug) out UInt (32 bits) else null
  val sleep: Bool             = if (config.exposeDebug) out Bool () else null
  val retired: Bool           = if (config.exposeDebug) out Bool () else null
  val illegal: Bool           = if (config.exposeDebug) out Bool () else null
  val debugBreak: Bool        = if (config.exposeDebug) out Bool () else null
  val debugState: UInt        = if (config.exposeDebug) out UInt (3 bits) else null
  val debugOpcode: UInt       = if (config.exposeDebug) out UInt (16 bits) else null
  val debugSlotIllegal: Bool  = if (config.exposeDebug) out Bool () else null
  val debugEventPending: Bool = if (config.exposeDebug) out Bool () else null
}

final class J2WishboneCoreFixture(
    config: J2CoreConfig,
    factory: J2CoreConfig => Seq[FiberPlugin],
    exposeInterrupts: Boolean
) extends Component {
  def this(config: J2CoreConfig, factory: J2CoreConfig => Seq[FiberPlugin]) =
    this(config, factory, false)
  def this(config: J2CoreConfig) = this(config, J2CorePlugins.apply _, false)
  def this(exposeDebug: Boolean = true) = this(J2CoreConfig(exposeDebug = exposeDebug))
  val io: J2WishboneCoreIo = new J2WishboneCoreIo(config, exposeInterrupts)
  val cpu: J2Core          = new J2Core(config.copy(eventInjection = true), factory)
  cpu.io.littleEndian := False
  cpu.io.resetRequest := False
  cpu.io.resetVector  := 0
  val instruction: J2AhbToWishbone = new J2AhbToWishbone
  val data: J2AhbToWishbone        = new J2AhbToWishbone
  J2Ahb.connect(cpu.io.ibus, instruction.io.ahb)
  J2Ahb.connect(cpu.io.dbus, data.io.ahb)
  io.ibus <> instruction.io.wb
  io.dbus <> data.io.wb
  cpu.io.interrupts := (if (exposeInterrupts) io.interrupts else B(0, config.interruptCount bits))
  cpu.io.nmi        := (if (exposeInterrupts) io.nmi else True)
  cpu.io.event <> io.event
  for ((name, port) <- io.elements if !Set("ibus", "dbus", "event", "interrupts", "nmi")(name))
    port.assignFromBits(cpu.io.elements.find(_._1 == name).get._2.asBits)
}
