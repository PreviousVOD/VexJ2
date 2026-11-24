package j2.core.ppb

import j2.bus.apb._
import spinal.core._
import spinal.lib._
import scala.language.postfixOps

/** Same private address on every CPU: count in bits 31:16, local ID in bits 15:0. */
final class J2SystemInfo(coreId: Int, coreCount: Int) extends Component {
  require(coreCount >= 1 && coreCount <= 65535 && coreId >= 0 && coreId < coreCount)
  val io: Io = new Io
  class Io extends Bundle {
    val bus: Apb4 = slave(Apb4(Apb4Config(8, 32)))
  }
  io.bus.PREADY  := True
  io.bus.PSLVERR := False
  io.bus.PRDATA  := 0
  when(io.bus.PADDR === 0) {
    io.bus.PRDATA := B((BigInt(coreCount) << 16) | coreId, 32 bits)
  }
}
