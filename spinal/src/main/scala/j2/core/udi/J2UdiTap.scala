package j2.core.udi

import spinal.core._
import spinal.lib._
import scala.language.postfixOps

case class J2UdiPins() extends Bundle with IMasterSlave {
  val tck: Bool                 = Bool()
  val tms: Bool                 = Bool()
  val tdi: Bool                 = Bool()
  val trstN: Bool               = Bool()
  val tdo: Bool                 = Bool()
  override def asMaster(): Unit = { out(tck, tms, tdi, trstN); in(tdo) }
}

sealed trait UdiTransport
object UdiTransport {
  case object Jtag extends UdiTransport
  case object Tunneled extends UdiTransport
}

/** One logical scan operation per strobe, synchronous to the always-running SoC clock. */
case class J2UdiScan() extends Bundle with IMasterSlave {
  val capture: Bool  = Bool()
  val shift: Bool    = Bool()
  val update: Bool   = Bool()
  val tapReset: Bool = Bool()
  val ir: Bool       = Bool()
  val tdi: Bool      = Bool()
  val tdo: Bool      = Bool()
  override def asMaster(): Unit = { out(capture, shift, update, tapReset, ir, tdi); in(tdo) }
}

object JtagTapState {
  // Standard 1149.1 state graph, encoded explicitly to make scan tests reproducible.
  private val transitions: Seq[(Int, Int)] = Seq(
    (0, 1),
    (2, 1),
    (9, 3),
    (5, 4),
    (5, 4),
    (8, 6),
    (7, 6),
    (8, 4),
    (2, 1),
    (0, 10),
    (12, 11),
    (12, 11),
    (15, 13),
    (14, 13),
    (15, 11),
    (2, 1)
  )
  def next(state: UInt, tms: Bool): UInt = {
    val result = UInt(4 bits)
    result := 0
    for ((pair, index) <- transitions.zipWithIndex)
      when(state === index)(result := Mux(tms, U(pair._1, 4 bits), U(pair._2, 4 bits)))
    result
  }
}

/** JTAG Transport. Each TCK half-period must span at least eight SoC clocks. */
final class J2JtagTransport extends Component {
  val pins: J2UdiPins = slave(J2UdiPins())
  val scan: J2UdiScan = master(J2UdiScan())
  private val tck = BufferCC(pins.tck, init = False)
  private val tms = BufferCC(pins.tms, init = True)
  private val previous = RegNext(tck) init False
  private val rise = tck && !previous
  private val fall = !tck && previous
  private val state = Reg(UInt(4 bits)) init 0
  private val next = JtagTapState.next(state, tms)
  scan.tdi := BufferCC(pins.tdi, init = False)
  scan.tapReset := !BufferCC(pins.trstN, init = False) || (rise && next === 0)
  scan.capture := rise && (state === 3 || state === 10)
  scan.shift := rise && (state === 4 || state === 11)
  scan.update := rise && (state === 8 || state === 15)
  scan.ir := state === 10 || state === 11 || state === 15
  private val reply = RegInit(False)
  when(fall)(reply := scan.tdo)
  when(rise)(state := next)
  when(scan.tapReset) { state := 0; reply := False }
  pins.tdo := reply
}

/** Committed target accesses and the state sampled on DR capture, in the SoC clock domain. */
case class J2UdiAccess() extends Bundle with IMasterSlave {
  val status: Bits         = Bits(32 bits)
  val data: Bits           = Bits(32 bits)
  val transferReady: Bool  = Bool()
  val loaderHeader: Bool   = Bool()
  val instruction: Bits    = Bits(16 bits)
  val command: Flow[Bits]  = Flow(Bits(16 bits))
  val received: Flow[Bits] = Flow(Bits(32 bits))
  val tapReset: Bool       = Bool()
  override def asMaster(): Unit = {
    in(status, data, transferReady, loaderHeader)
    out(instruction, tapReset)
    master(command, received)
  }
}

/** Register and mailbox scan semantics shared by JTAG Transport and Tunneled Transport. */
final class J2UdiTap(idcode: BigInt) extends Component {
  val scan: J2UdiScan = slave(J2UdiScan())
  val host: J2UdiAccess = master(J2UdiAccess())
  val idcodeIr: Bits       = B(0xeffd, 16 bits)
  val ir: Bits             = Reg(Bits(16 bits)) init idcodeIr
  val irShift: Bits        = Reg(Bits(16 bits)) init 0
  val drShift: Bits        = Reg(Bits(32 bits)) init 0
  val bypass: Bool         = RegInit(False)
  val dataPhase: Bool      = RegInit(False)
  val capturedReady: Bool  = RegInit(False)
  val capturedHeader: Bool = RegInit(False)
  val count: UInt          = Reg(UInt(6 bits)) init 0
  val isBypass: Bool       = ir(15 downto 12) === 15
  val isIdcode: Bool       = ir(15 downto 12) === 14
  val isStatus: Bool       = ir(15 downto 12) === 2
  host.instruction    := ir
  host.command.valid  := False; host.command.payload  := irShift
  host.received.valid := False; host.received.payload := drShift
  host.tapReset := scan.tapReset
  scan.tdo := Mux(scan.ir, irShift(0), Mux(isBypass, bypass, drShift(0)))
  when(scan.capture && scan.ir)(irShift := idcodeIr)
  when(scan.shift && scan.ir)(irShift := scan.tdi ## irShift(15 downto 1))
  when(scan.update && scan.ir) {
    when(ir =/= irShift) {
      ir               := irShift
      host.command.valid := True
      dataPhase        := False
    }
  }
  when(scan.capture && !scan.ir) {
    count          := 0
    bypass         := False
    capturedHeader := host.loaderHeader
    capturedReady  := host.transferReady
    when(isIdcode) {
      drShift := B(idcode, 32 bits)
    } elsewhen (isStatus) {
      drShift := host.status
    } otherwise {
      drShift := Mux(
        dataPhase,
        host.data,
        B(0x4a320000L, 32 bits) | host.transferReady.asBits.resize(32)
      )
    }
  }
  when(scan.shift && !scan.ir) {
    bypass  := scan.tdi
    drShift := scan.tdi ## drShift(31 downto 1)
    when(count =/= 63)(count := count + 1)
  }
  when(scan.update && !scan.ir) {
    when(!isBypass && !isStatus && !isIdcode) {
      // ASERAM WRITE accepts its descriptor in the first DR32 after Update-IR.
      // Subsequent words use the normal SDSR/SDDR handshake.
      when(dataPhase || (capturedHeader && count === 32)) {
        when(count === 32 && capturedReady)(host.received.valid := True)
        dataPhase := False
      } otherwise
        when(count =/= 0 && capturedReady)(dataPhase := True)
    }
  }
  when(scan.tapReset) {
    ir := idcodeIr
    dataPhase := False
    count := 0
    host.command.valid := False
    host.received.valid := False
  }
}
