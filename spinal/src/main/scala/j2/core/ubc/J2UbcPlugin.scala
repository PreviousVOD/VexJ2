package j2.core.ubc

import j2.bus.apb._
import j2.core._
import j2.periph._
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin

trait J2UbcService {
  def aseRegisters: Apb4
  def userRegisters: Apb4
  def aseMatches: J2UbcMatches
  def userMatches: J2UbcMatches
}

/** Diagnostic observation and register banks. Precise entry/return is a later consumer. */
final class J2UbcPlugin extends FiberPlugin with J2UbcService {
  val allocation = during build new Area {
    val aseBus  = Apb4(Apb4Config(8, 32))
    val userBus = Apb4(Apb4Config(8, 32))
    val ase     = J2UbcMatches(10)
    val user    = J2UbcMatches(2)
  }
  override def aseRegisters  = allocation.get.aseBus
  override def userRegisters = allocation.get.userBus
  override def aseMatches    = allocation.get.ase
  override def userMatches   = allocation.get.user
  val logic = during build new Area {
    val s    = host[J2ScheduleService].schedule
    val d    = host[J2DecodeService].decode
    val f    = host[J2FetchService].fetch
    val t    = host[J2TrapService].trap
    val m    = host[J2MemoryService].memory
    val ase  = new J2Ubc(ase = true)
    val user = new J2Ubc(ase = false)
    ase.io.bus <> aseRegisters
    user.io.bus <> userRegisters
    for (bank <- Seq(ase, user)) {
      bank.io.observe := !host[j2.core.udi.J2DebugService].debug.mode
      bank.io.instruction.valid := s.advance && !host[
        j2.core.udi.J2DebugService
      ].debug.hold && d.startInstruction && !f.fault && f.legal &&
        !(d.delaySlot && f.delaySlotIllegal) && !t.inService
      bank.io.instruction.payload := f.pc
      bank.io.data <> m.completed
    }
    aseMatches  := ase.io.matches
    userMatches := user.io.matches
  }
}
