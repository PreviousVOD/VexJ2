package j2.core.regfile

import j2.core._
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin
import spinal.core.fiber.Handle

final class J2RegisterPlugin(udiEnabled: Boolean = false)
    extends FiberPlugin
    with J2RegisterService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val port: J2RegisterPort    = new J2RegisterPort
    val file: J2PipelineRegFile = new J2PipelineRegFile(udiEnabled)
    port.x  := file.io.x
    port.y  := file.io.y
    port.r0 := file.io.r0
    // ASE samples SP only after the pipeline and delayed writes have drained.
    port.sp := (if (udiEnabled) file.io.committedSp else file.io.sp)
  }
  override def registers: J2RegisterPort = allocation.get.port

  val logic: Handle[Logic] = during build new Logic
  class Logic extends Area {
    val io: J2PipelineRegFile#Io = allocation.get.file.io
    val s: J2SchedulePort        = host[J2ScheduleService].schedule
    val m: J2MemoryPort          = host[J2MemoryService].memory
    val e: J2ExecutePort         = host[J2ExecuteService].execute
    val pc: J2ArchitecturalPort  = host[J2ArchitecturalService].architectural
    if (udiEnabled) {
      val debug = host[j2.core.udi.J2DebugService].debug
      io.debugSp.valid   := debug.swap.valid
      io.debugSp.payload := debug.swap.payload(95 downto 64).asUInt
    }
    io.slot           := s.advance
    io.readX          := s.state.ex.regX
    io.readY          := s.state.ex.regY
    io.writeW.enable  := s.state.wbAction.regWriteW && m.readValid
    io.writeW.address := s.state.wb.regW
    io.writeW.data    := m.read
    io.writeZ.enable := s.state.exAction.regWriteZ && !m.fault &&
      (s.state.exAction.zSelect =/= J2ZBusSelect.WBUS || m.readValid)
    if (udiEnabled) {
      val saved      = j2.core.udi.J2AsePc.register
      when(s.state.ex.regY === saved)(registers.y      := host[j2.core.udi.J2DebugService].debug.savedPc)
      when(s.state.ex.regZ === saved)(io.writeZ.enable := False)
    }
    io.writeZ.address := s.state.ex.regZ
    io.writeZ.data    := Mux(s.state.exAction.prWritePc, pc.pc, e.zbus)
  }
}
