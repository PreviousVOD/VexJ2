package j2.board

import j2.board.wukong_v1.{J2AhbDdrBridge, J2MigPort, J2WukongSoc}
import spinal.lib._
import spinal.lib.io.TriStateArray
import spinal.core._
import scala.language.postfixOps

final class WukongSocFixture(romHex: String, littleEndian: Boolean) extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val clock: Bool            = in Bool ()
    val memoryClock: Bool      = in Bool ()
    val reset: Bool            = in Bool ()
    val uartRx: Bool           = in Bool ()
    val uartTx: Bool           = out Bool ()
    val spiCs: Bool            = out Bool ()
    val spiClk: Bool           = out Bool ()
    val spiData: TriStateArray = master(TriStateArray(4))
    val native: J2MigPort      = master(J2MigPort())
  }
  val busDomain: ClockDomain =
    ClockDomain(io.clock, io.reset, frequency = FixedFrequency(J2WukongSoc.clockHz Hz))
  val memoryDomain: ClockDomain =
    ClockDomain(io.memoryClock, io.reset, frequency = FixedFrequency(83333333 Hz))
  val soc: J2WukongSoc = busDomain(new J2WukongSoc(romHex, littleEndian))
  soc.io.uartRx    := io.uartRx; io.uartTx    := soc.io.uartTx
  soc.io.gpio.read := 0
  io.spiCs         := soc.io.spiCs; io.spiClk := soc.io.spiClk; io.spiData <> soc.io.spiData
  val bridge: J2AhbDdrBridge =
    new J2AhbDdrBridge(busDomain, memoryDomain, J2WukongSoc.memoryBase, J2WukongSoc.memoryBytes)
  bridge.io.bus <> soc.io.memory; bridge.io.native <> io.native
  bridge.io.calibrated := !io.reset
}
