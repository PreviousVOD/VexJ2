package j2.core

import spinal.core._
import spinal.lib._
import scala.language.postfixOps

final class J2RegisterWrite extends Bundle {
  val enable: Bool  = Bool()
  val address: UInt = UInt(5 bits)
  val data: UInt    = UInt(32 bits)
}

object J2RegisterWrite {
  def empty(): J2RegisterWrite = {
    val value = new J2RegisterWrite
    value.enable  := False
    value.address := 0
    value.data    := 0
    value
  }
}

final class J2PipelineRegFile(udiEnabled: Boolean = false) extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val debugSp: Flow[UInt]     = if (udiEnabled) slave(Flow(UInt(32 bits))) else null
    val committedSp: UInt       = if (udiEnabled) out UInt (32 bits) else null
    val sp: UInt                = out UInt (32 bits)
    val slot: Bool              = in Bool ()
    val readX: UInt             = in UInt (5 bits)
    val readY: UInt             = in UInt (5 bits)
    val writeW: J2RegisterWrite = in(new J2RegisterWrite)
    val writeZ: J2RegisterWrite = in(new J2RegisterWrite)
    val x: UInt                 = out UInt (32 bits)
    val y: UInt                 = out UInt (32 bits)
    val r0: UInt                = out UInt (32 bits)
    val writeData: UInt         = out UInt (32 bits)
  }

  private val registers = Vec(Reg(UInt(32 bits)) init 0, 21)
  private val z1        = Reg(J2RegisterWrite.empty())
  private val z2        = Reg(J2RegisterWrite.empty())

  private def read(address: UInt): UInt =
    Mux(
      io.writeW.enable && io.writeW.address === address,
      io.writeW.data,
      Mux(
        z1.enable && z1.address === address,
        z1.data,
        Mux(z2.enable && z2.address === address, z2.data, registers(address))
      )
    )

  io.x         := read(io.readX)
  io.y         := read(io.readY)
  io.r0        := read(U(0, 5 bits))
  io.sp        := read(U(15, 5 bits))
  io.writeData := Mux(z2.enable, z2.data, io.writeW.data)

  when(io.slot) {
    when(io.writeW.enable || z2.enable) {
      when(z2.enable) {
        registers(z2.address) := z2.data
      } otherwise {
        registers(io.writeW.address) := io.writeW.data
      }
    }
    z2 := z1
    z1 := io.writeZ
  }

  if (udiEnabled) {
    io.committedSp := registers(15)
    when(io.debugSp.valid)(registers(15) := io.debugSp.payload)
  }
  when(ClockDomain.current.isResetActive) {
    for (index <- 0 until 21) registers(index) := 0
    z1                                         := J2RegisterWrite.empty()
    z2                                         := J2RegisterWrite.empty()
  }
}
