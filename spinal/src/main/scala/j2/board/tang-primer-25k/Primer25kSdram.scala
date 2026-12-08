package j2.board.tang_primer_25k

import j2.bus.J2MemoryPort
import spinal.core._
import spinal.lib._
import spinal.lib.bus.bmb.{Bmb, BmbParameter}
import spinal.lib.io.TriState
import spinal.lib.memory.sdram.sdr.{BmbSdramCtrl, W9825G6JH6}
import scala.language.postfixOps

/** The module presents eight open banks across two x16 ranks. The high
  * logical bank bit selects the chip through the Dock's single CS wire.
  */
final class Primer25kSdram extends Component {
  val port: J2MemoryPort = slave(J2MemoryPort())
  val rank: Bool         = out Bool ()
  val command: Bits      = out Bits (3 bits) // RAS#, CAS#, WE#
  val addr: Bits         = out Bits (13 bits)
  val bank: Bits         = out Bits (2 bits)
  val mask: Bits         = out Bits (2 bits)
  val dq: TriState[Bits] = master(TriState(Bits(16 bits)))

  private val layout = W9825G6JH6.layout.copy(bankWidth = 3)
  // Leave a spare clock to repeat global commands on rank 1. The shorter
  // refresh period covers rounding to clocks and precharging open banks.
  private val timing = W9825G6JH6.timingGrade7.copy(
    tREF = 56 ms, tRFC = 120 ns, tRP = 80 ns, tRCD = 80 ns, cMRD = 3
  )
  private val controller = BmbSdramCtrl(
    BmbParameter(addressWidth = layout.byteAddressWidth, dataWidth = 16,
      sourceWidth = 0, contextWidth = 0, lengthWidth = 1),
    layout, timing, CAS = 3
  )
  private val bmb = controller.io.bmb
  private val highHalf = RegInit(False)
  when(bmb.cmd.fire)(highHalf := !highHalf)
  bmb.cmd.valid   := port.cmd.valid
  bmb.cmd.opcode  := Bmb.Cmd.Opcode.READ
  when(port.cmd.write)(bmb.cmd.opcode := Bmb.Cmd.Opcode.WRITE)
  // BmbSdramCtrl decodes row | bank | column. Keep the rank at byte address bit 25.
  bmb.cmd.address := (port.cmd.address(24 downto 12) ## port.cmd.address(25) ##
    port.cmd.address(11 downto 2) ## highHalf ## False).asUInt
  bmb.cmd.data    := Mux(highHalf, port.cmd.data(31 downto 16), port.cmd.data(15 downto 0))
  bmb.cmd.mask    := Mux(highHalf, port.cmd.mask(3 downto 2), port.cmd.mask(1 downto 0))
  bmb.cmd.length  := 1
  bmb.cmd.last    := True
  bmb.cmd.source  := 0
  bmb.cmd.context := 0
  port.cmd.ready  := highHalf && bmb.cmd.ready

  // The AHB endpoint holds one word outstanding. Always drain both BMB
  // responses so the controller never needs to stall the chips via CKE
  // (the module straps CKE high).
  private val secondResponse = RegInit(False)
  private val result = Reg(Bits(32 bits))
  private val resultValid = RegInit(False)
  bmb.rsp.ready := True
  when(port.rsp.fire)(resultValid := False)
  when(bmb.rsp.fire) {
    secondResponse := !secondResponse
    when(secondResponse) {
      result(31 downto 16) := bmb.rsp.data
      resultValid := True
    } otherwise {
      result(15 downto 0) := bmb.rsp.data
    }
  }
  port.rsp.valid := resultValid
  port.rsp.data  := result
  port.rsp.error := False

  private val chip = controller.io.sdram
  private val operation = chip.RASn ## chip.CASn ## chip.WEn
  private val global = !chip.CSn && (operation === B"000" || operation === B"001" ||
    (operation === B"010" && chip.ADDR(10)))
  private val repeatGlobal = RegNext(global) init False
  private val savedCommand = RegNextWhen(operation, global)
  // The library holds ADDR and BA through its timing bubbles. PRECHARGE ALL,
  // REFRESH and LOAD MODE go to both chips in consecutive physical cycles.
  rank    := repeatGlobal || (!global && chip.BA(2))
  command := Mux(repeatGlobal, savedCommand, Mux(chip.CSn, B"111", operation))
  addr    := chip.ADDR
  bank    := chip.BA(1 downto 0)
  mask    := chip.DQM
  dq.write       := chip.DQ.write
  dq.writeEnable := chip.DQ.writeEnable(0)
  // W9825G6KH timing diagram 11.1: with CL3 the chip launches data at
  // tAC after edge READ+2 for sampling at READ+3. Capture it halfway
  // between those edges, then align it with BmbSdramCtrl's response.
  chip.DQ.read   := RegNext(dq.read)
}
