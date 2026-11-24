package j2.core.ubc

import j2.bus.apb._
import j2.core._
import j2.periph._
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin
import j2.core.udi.J2DebugPort
import spinal.core.fiber.Handle

trait J2UbcService {
  def aseRegisters: Apb4
  def userRegisters: Apb4
  def aseBeforePc: Bool
  def aseMatches: J2UbcMatches
  def userMatches: J2UbcMatches
}

/** Core-private comparator banks and instruction/data observations. */
final class J2UbcPlugin extends FiberPlugin with J2UbcService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val aseBus: Apb4       = Apb4(Apb4Config(8, 32))
    val userBus: Apb4      = Apb4(Apb4Config(8, 32))
    val beforePc: Bool     = Bool()
    val ase: J2UbcMatches  = J2UbcMatches(10)
    val user: J2UbcMatches = J2UbcMatches(2)
  }
  override def aseRegisters: Apb4        = allocation.get.aseBus
  override def userRegisters: Apb4       = allocation.get.userBus
  override def aseBeforePc: Bool         = allocation.get.beforePc
  override def aseMatches: J2UbcMatches  = allocation.get.ase
  override def userMatches: J2UbcMatches = allocation.get.user
  val logic: Handle[Logic]               = during build new Logic
  class Logic extends Area {
    val s: J2SchedulePort = host[J2ScheduleService].schedule
    val d: J2DecodePort   = host[J2DecodeService].decode
    val f: J2FetchPort    = host[J2FetchService].fetch
    val t: J2TrapPort     = host[J2TrapService].trap
    val m: J2MemoryPort   = host[J2MemoryService].memory
    val ase: J2Ubc        = new J2Ubc(ase = true)
    val user: J2Ubc       = new J2Ubc(ase = false)
    ase.io.bus <> aseRegisters
    user.io.bus <> userRegisters
    val debug: J2DebugPort = host[j2.core.udi.J2DebugService].debug
    val admitted: Bool = s.advance && !debug.hold && d.startInstruction && !f.fault && f.legal &&
      !(d.delaySlot && f.delaySlotIllegal) && !t.inService
    for (bank <- Seq(ase, user)) {
      bank.io.observe             := !debug.mode
      bank.io.instruction.payload := f.pc
      bank.io.data <> m.completed
    }
    user.io.instruction.valid := admitted
    ase.io.instruction.valid  := admitted || debug.breakBefore
    aseBeforePc               := ase.io.beforePc.orR
    aseMatches                := ase.io.matches
    userMatches               := user.io.matches
  }
}
