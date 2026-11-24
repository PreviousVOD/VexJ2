package j2.board.wukong_v1

import spinal.core._
import spinal.lib._
import scala.language.postfixOps

case class J2MigPort() extends Bundle with IMasterSlave {
  val address: UInt     = UInt(28 bits)
  val command: Bits     = Bits(3 bits)
  val enable: Bool      = Bool()
  val writeEnable: Bool = Bool()
  val writeEnd: Bool    = Bool()
  val writeData: Bits   = Bits(128 bits)
  val readData: Bits    = Bits(128 bits)
  val writeMask: Bits   = Bits(16 bits)
  val ready: Bool       = Bool()
  val writeReady: Bool  = Bool()
  val readValid: Bool   = Bool()
  val readEnd: Bool     = Bool()
  override def asMaster(): Unit = {
    out(address, command, enable, writeEnable, writeEnd, writeData, writeMask)
    in(ready, writeReady, readData, readValid, readEnd)
  }
}
case class J2DdrRequest() extends Bundle {
  val address: UInt = UInt(32 bits)
  val data: Bits    = Bits(32 bits)
  val select: Bits  = Bits(4 bits)
  val write: Bool   = Bool()
}
case class J2DdrResponse() extends Bundle {
  val data: Bits  = Bits(32 bits)
  val error: Bool = Bool()
}

/** One outstanding burst. A timeout poisons the backend until coordinated reset: pending write data
  * or a delayed read must never be paired with another request.
  */
final class J2MigBackend(base: BigInt, size: BigInt, timeoutBits: Int = 20) extends Component {
  require(base >= 0 && base % 16 == 0 && size > 0 && size % 16 == 0)
  require(size <= (BigInt(1) << 28) && base + size <= (BigInt(1) << 32))
  require(timeoutBits >= 4)
  val io: Io = new Io
  class Io extends Bundle {
    val request: Stream[J2DdrRequest]   = slave(Stream(J2DdrRequest()))
    val response: Stream[J2DdrResponse] = master(Stream(J2DdrResponse()))
    val native: J2MigPort               = master(J2MigPort())
    val calibrated: Bool                = in Bool ()
  }
  object State extends SpinalEnum {
    val IDLE: E     = newElement()
    val DATA: E     = newElement()
    val COMMAND: E  = newElement()
    val READ: E     = newElement()
    val RESPONSE: E = newElement()
  }
  val state: State.C          = RegInit(State.IDLE)
  val request: J2DdrRequest   = Reg(J2DdrRequest())
  val response: J2DdrResponse = Reg(J2DdrResponse())
  val poisoned: Bool          = RegInit(False)
  val watchdog: UInt          = Reg(UInt(timeoutBits bits)) init 0
  val offset: UInt            = request.address - U(base, 32 bits)
  val slot: UInt              = offset(3 downto 2)
  io.request.ready      := state === State.IDLE && (io.calibrated || poisoned)
  io.response.valid     := state === State.RESPONSE
  io.response.payload   := response
  io.native.address     := ((offset >> 4) << 3).resized
  io.native.command     := Mux(request.write, B"000", B"001")
  io.native.enable      := state === State.COMMAND && io.calibrated && !poisoned
  io.native.writeEnable := state === State.DATA && io.calibrated && !poisoned
  io.native.writeEnd    := True
  // Lowest MIG byte is lowest memory address; SH-2 lane 3 is SH-2's first byte.
  io.native.writeData := 0
  io.native.writeMask := B(0xffff, 16 bits)
  for (word <- 0 until 4; byte <- 0 until 4)
    when(slot === word) {
      io.native.writeData((word * 4 + byte) * 8, 8 bits) := request.data((3 - byte) * 8, 8 bits)
      io.native.writeMask(word * 4 + byte)               := !request.select(3 - byte)
    }
  val readWord: Bits = io.native.readData.subdivideIn(32 bits)(slot)
  when(state === State.DATA || state === State.COMMAND || state === State.READ) {
    watchdog := watchdog + 1
  }
  when(io.request.fire) {
    request       := io.request.payload
    response.data := 0; response.error := False; watchdog := 0
    val address = io.request.address.resize(33)
    when(poisoned || address < U(base, 33 bits) || address >= U(base + size, 33 bits)) {
      response.error := True; state := State.RESPONSE
    } elsewhen (io.request.write && !io.request.select.orR) {
      state := State.RESPONSE
    } otherwise {
      state := Mux(io.request.write, State.DATA, State.COMMAND)
    }
  }
  when(io.native.writeEnable && io.native.writeReady) { state := State.COMMAND; watchdog := 0 }
  when(io.native.enable && io.native.ready) {
    state := Mux(request.write, State.RESPONSE, State.READ); watchdog := 0
  }
  when(state === State.READ && io.native.readValid) {
    for (byte <- 0 until 4) response.data((3 - byte) * 8, 8 bits) := readWord(byte * 8, 8 bits)
    response.error                                                := !io.native.readEnd
    when(!io.native.readEnd)(poisoned := True)
    state                                                         := State.RESPONSE
  }
  when(io.response.fire)(state := State.IDLE)
  when(state === State.DATA || state === State.COMMAND || state === State.READ) {
    when(watchdog.andR || !io.calibrated) {
      poisoned := True; response.error := True; response.data := 0; state := State.RESPONSE
    }
  }
}
