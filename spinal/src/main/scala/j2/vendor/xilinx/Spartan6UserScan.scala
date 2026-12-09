package j2.vendor.xilinx

import j2.core.udi.{J2UserScan, JtagTapState}
import spinal.core._
import spinal.lib._
import scala.language.postfixOps

private final class Spartan6Bscan extends BlackBox {
  setDefinitionName("BSCAN_SPARTAN6")
  addGeneric("JTAG_CHAIN", 4)
  val TCK: Bool   = out Bool ()
  val TMS: Bool   = out Bool ()
  val TDI: Bool   = out Bool ()
  val SEL: Bool   = out Bool ()
  val RESET: Bool = out Bool ()
  val TDO: Bool   = in Bool ()
}

/** FPGA TCK can stop in any TAP state. Hold each event and its TDI until the next event. */
final class Spartan6UserScan extends Component {
  val user: J2UserScan = master(J2UserScan())
  private val bscan = new Spartan6Bscan
  private val cableClock = ClockDomain(bscan.TCK, ClockDomain.current.readResetWire)
  private val cable = new ClockingArea(cableClock) {
    val state: UInt = Reg(UInt(4 bits)) init 0
    state := JtagTapState.next(state, bscan.TMS)
    // Decode the state before the rising edge, including the shift on the edge leaving Shift-DR.
    val capture: Bool = state === 3
    val shift: Bool = state === 4
    val update: Bool = state === 8
    val eventBits: Bits = Reg(Bits(3 bits)) init 0
    val eventToggle: Bool = RegInit(False)
    when(bscan.SEL && (capture || shift || update)) {
      eventBits := capture ## update ## bscan.TDI
      eventToggle := !eventToggle
    }
  }

  private val toggle = BufferCC(cable.eventToggle, init = False)
  private val previous = RegNext(toggle) init False
  private val event = toggle =/= previous
  private val sample = Bits(3 bits)
  sample.addTag(crossClockDomain)
  sample := cable.eventBits
  user.tapReset := BufferCC(bscan.RESET, init = True)
  user.capture := event && sample(2)
  user.update := event && sample(1)
  user.shift := event && !sample(2) && !sample(1)
  user.tdi := sample(0)
  bscan.TDO := user.tdo
}
