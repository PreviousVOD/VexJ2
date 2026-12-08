package j2.periph

import spinal.core._
import scala.language.postfixOps

/** FPGA power-on reset with asynchronous assertion and synchronous release in the system domain. */
final class J2Reset(powerOnBits: Int = 8, releaseCycles: Int = 3) extends Component {
  require(powerOnBits > 0, "power-on counter needs at least one bit")
  require(releaseCycles >= 2, "reset release needs at least two synchronizer stages")

  val io: Io = new Io
  class Io extends Bundle {
    val referenceClock: Bool = in Bool ()
    val systemClock: Bool    = in Bool ()
    val externalReset: Bool  = in Bool () // Active high.
    val clockLocked: Bool    = in Bool ()
    val reset: Bool          = out Bool () // Active high.
  }

  // FPGA configuration initializes the counter even when the reset button is never pressed.
  private val powerOn = new ClockingArea(
    ClockDomain(io.referenceClock, config = ClockDomainConfig(resetKind = BOOT))
  ) {
    val count: UInt = Reg(UInt(powerOnBits bits)) init 0
    when(!count.andR)(count := count + 1)
  }
  private val request = !powerOn.count.andR || io.externalReset || !io.clockLocked
  request.addTag(crossClockDomain)
  private val release = new ClockingArea(
    ClockDomain(
      io.systemClock,
      request,
      config = ClockDomainConfig(resetKind = ASYNC, resetActiveLevel = HIGH)
    )
  ) {
    val stages: Bits =
      Reg(Bits(releaseCycles bits)) init B((BigInt(1) << releaseCycles) - 1, releaseCycles bits)
    stages := stages |>> 1
  }
  io.reset := release.stages(0)
}
