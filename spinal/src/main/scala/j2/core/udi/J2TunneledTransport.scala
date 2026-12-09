package j2.core.udi

import spinal.core._
import spinal.lib._
import scala.language.postfixOps

/** Selected events from an FPGA user data register, delivered in the SoC clock domain. */
case class J2UserScan() extends Bundle with IMasterSlave {
  val capture: Bool  = Bool()
  val shift: Bool    = Bool()
  val update: Bool   = Bool()
  val tapReset: Bool = Bool()
  val tdi: Bool      = Bool()
  val tdo: Bool      = Bool()
  override def asMaster(): Unit = { out(capture, shift, update, tapReset, tdi); in(tdo) }
}

/** Tunneled Transport. Only the outer Update-DR can commit an H-UDI scan. */
final class J2TunneledTransport extends Component {
  val user: J2UserScan = slave(J2UserScan())
  val scan: J2UdiScan  = master(J2UdiScan())

  private object Phase extends SpinalEnum {
    val idle: E      = newElement()
    val selector: E  = newElement()
    val width: E     = newElement()
    val payload: E   = newElement()
    val trailer: E   = newElement()
    val complete: E  = newElement()
    val malformed: E = newElement()
  }
  private val phase = RegInit(Phase.idle)
  private val ir = RegInit(False)
  private val count = Reg(UInt(7 bits))
  private val widthBit = Reg(UInt(3 bits))
  private val width = (user.tdi ## count(6 downto 1)).asUInt
  private val validWidth = Mux(ir, width === 4 || width === 8 || width === 16, width >= 1 && width <= 32)
  private val reply = RegInit(False)

  user.tdo := reply
  scan.ir := ir
  scan.tdi := user.tdi
  scan.capture := user.shift && phase === Phase.width && widthBit === 6 && validWidth
  scan.shift := user.shift && phase === Phase.payload
  scan.update := !user.tapReset && user.update && phase === Phase.complete
  scan.tapReset := user.tapReset || (user.update && phase =/= Phase.complete)

  when(user.tapReset || user.update) {
    phase := Phase.idle
  } elsewhen(user.capture) {
    phase := Phase.selector
  } elsewhen(user.shift) {
    switch(phase) {
      is(Phase.selector) {
        ir := !user.tdi
        widthBit := 0
        phase := Phase.width
      }
      is(Phase.width) {
        count := width
        widthBit := widthBit + 1
        when(widthBit === 6) {
          phase := Mux(validWidth, Phase.payload, Phase.malformed)
        }
      }
      is(Phase.payload) {
        reply := scan.tdo
        count := count - 1
        when(count === 1) {
          count := 4
          phase := Phase.trailer
        }
      }
      is(Phase.trailer) {
        count := count - 1
        when(user.tdi)(phase := Phase.malformed)
          .elsewhen(count === 1)(phase := Phase.complete)
      }
      is(Phase.complete)(phase := Phase.malformed)
    }
  }
}
