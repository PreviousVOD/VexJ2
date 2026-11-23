package j2.core.udi

import spinal.core._
import spinal.lib._

case class J2UdiPins() extends Bundle with IMasterSlave {
  val tck, tms, tdi, trstN, tdo = Bool()
  override def asMaster(): Unit = { out(tck, tms, tdi, trstN); in(tdo) }
}

/** Emulation TAP, sampled in the system domain. Each TCK half-period must span >=8 clocks. */
final class J2UdiTap(idcode: BigInt) extends Component {
  val io = new Bundle {
    val pins          = slave(J2UdiPins())
    val status, data  = in Bits (32 bits)
    val transferReady = in Bool ()
    val loaderHeader  = in Bool ()
    val instruction   = out Bits (16 bits)
    val command       = master(Flow(Bits(16 bits)))
    val received      = master(Flow(Bits(32 bits)))
    val reset         = out Bool ()
  }
  val tck      = BufferCC(io.pins.tck, init = False)
  val tms      = BufferCC(io.pins.tms, init = True)
  val tdi      = BufferCC(io.pins.tdi, init = False)
  val trstN    = BufferCC(io.pins.trstN, init = False)
  val previous = RegNext(tck) init False
  val rise     = tck && !previous
  val fall     = !tck && previous
  // Standard 1149.1 state graph, encoded explicitly to make scan tests reproducible.
  val state = Reg(UInt(4 bits)) init 0
  val next  = UInt(4 bits)
  next := 0
  val transitions = Seq(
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
  for ((pair, index) <- transitions.zipWithIndex)
    when(state === index)(next := Mux(tms, U(pair._1, 4 bits), U(pair._2, 4 bits)))
  val idcodeIr      = B(0xeffd, 16 bits)
  val ir            = Reg(Bits(16 bits)) init idcodeIr
  val irShift       = Reg(Bits(16 bits)) init 0
  val drShift       = Reg(Bits(32 bits)) init 0
  val bypass        = RegInit(False)
  val dataPhase     = RegInit(False)
  val capturedReady = RegInit(False)
  val capturedHeader = RegInit(False)
  val count         = Reg(UInt(6 bits)) init 0
  val isBypass      = ir(15 downto 12) === 15
  val isIdcode      = ir(15 downto 12) === 14
  val isStatus      = ir(15 downto 12) === 2
  val tdo           = RegInit(False)
  io.pins.tdo       := tdo
  io.instruction    := ir
  io.command.valid  := False; io.command.payload  := irShift
  io.received.valid := False; io.received.payload := drShift
  io.reset          := !trstN || (rise && next === 0)
  when(fall) {
    tdo := Mux(state === 11, irShift(0), Mux(isBypass, bypass, drShift(0)))
  }
  when(rise) {
    state := next
    switch(state) {
      is(10)(irShift := idcodeIr)
      is(11)(irShift := tdi ## irShift(15 downto 1))
      is(15) {
        when(ir =/= irShift) {
          ir               := irShift
          io.command.valid := True
          dataPhase        := False
        }
      }
      is(3) {
        count         := 0
        bypass        := False
        capturedHeader := io.loaderHeader
        capturedReady := io.transferReady
        when(isIdcode) {
          drShift := B(idcode, 32 bits)
        } elsewhen (isStatus) {
          drShift := io.status
        } otherwise {
          drShift := Mux(dataPhase, io.data, B(0x4a320000L, 32 bits) | io.transferReady.asBits.resize(32))
        }
      }
      is(4) {
        bypass  := tdi
        drShift := tdi ## drShift(31 downto 1)
        when(count =/= 63)(count := count + 1)
      }
      is(8) {
        when(!isBypass && !isStatus && !isIdcode) {
          // ASERAM WRITE accepts its descriptor in the first DR32 after Update-IR.
          // Subsequent words use the normal SDSR/SDDR handshake.
          when(dataPhase || (capturedHeader && count === 32)) {
            when(count === 32 && capturedReady)(io.received.valid := True)
            dataPhase := False
          } otherwise
            when(count =/= 0 && capturedReady)(dataPhase := True)
        }
      }
    }
  }
  when(io.reset) {
    state := 0; ir := idcodeIr; dataPhase := False; count := 0
    io.command.valid := False; io.received.valid := False; tdo := False
  }
}
