package j2.periph

import j2.bus.J2Apb
import spinal.core._
import spinal.lib._
import j2.bus.apb.Apb4
import scala.language.postfixOps

/** Per-core reset holds and SH-2 reset-table addresses. CPU0's table is fixed at zero. */
final class J2CoreControl(val coreCount: Int = 4) extends Component {
  require(coreCount >= 1 && coreCount <= 32)
  val io: Io = new Io
  class Io extends Bundle {
    val bus: Apb4              = slave(J2Apb())
    val resetRequest: Bits     = out Bits (coreCount bits)
    val resetVector: Vec[UInt] = out Vec (UInt(32 bits), coreCount)
  }
  private val requests = Reg(Bits(coreCount bits)) init ((BigInt(1) << coreCount) - 2)
  private val vectors  = Vec.fill(coreCount)(Reg(UInt(32 bits)) init 0)
  io.resetRequest := requests
  io.resetVector  := vectors
  io.bus.PREADY   := True
  io.bus.PSLVERR  := False
  io.bus.PRDATA   := 0
  when(io.bus.PADDR === 0) {
    io.bus.PRDATA := requests.resized
    when(io.bus.fire && io.bus.PWRITE) {
      for (core <- 0 until coreCount)
        when(io.bus.PSTRB(core / 8))(requests(core) := io.bus.PWDATA(core))
    }
  }
  for (core <- 1 until coreCount)
    when(io.bus.PADDR === 4 + core * 4) {
      io.bus.PRDATA := vectors(core).asBits
      when(io.bus.fire && io.bus.PWRITE) {
        for (lane <- 0 until 4)
          when(io.bus.PSTRB(lane)) {
            vectors(core)(lane * 8, 8 bits) := io.bus.PWDATA(lane * 8, 8 bits).asUInt
          }
        // The table contains two aligned 32-bit vector words.
        vectors(core)(1 downto 0) := 0
      }
    }
}
