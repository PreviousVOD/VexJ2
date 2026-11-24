package j2.core.execute

import j2.core._
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin
import spinal.core.fiber.Handle

final class J2ExecutePlugin extends FiberPlugin with J2ExecuteService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val port: J2ExecutePort  = new J2ExecutePort
    val datapath: J2Datapath = new J2Datapath
    port.xbus             := datapath.io.xbus
    port.ybus             := datapath.io.ybus
    port.zbus             := datapath.io.zbus
    port.memoryAddress    := datapath.io.memoryAddress
    port.memoryWriteData  := datapath.io.memoryWriteData
    port.arithmeticResult := datapath.io.arithmeticResult
    port.arithmeticSr     := datapath.io.arithmeticSr
    port.logicSr          := datapath.io.logicSr
    port.shiftT           := datapath.io.shiftT
  }
  override def execute: J2ExecutePort = allocation.get.port

  val logic: Handle[Logic] = during build new Logic
  class Logic extends Area {
    val io: J2Datapath#Io       = allocation.get.datapath.io
    val s: J2SchedulePort       = host[J2ScheduleService].schedule
    val r: J2RegisterPort       = host[J2RegisterService].registers
    val pc: J2ArchitecturalPort = host[J2ArchitecturalService].architectural
    val m: J2MemoryPort         = host[J2MemoryService].memory
    val mul: J2MultiplyPort     = host[J2MultiplyService].multiply
    io.ex              := s.state.ex
    io.exStall         := s.state.exAction
    io.regX            := r.x
    io.regY            := r.y
    io.reg0            := r.r0
    io.pc              := pc.pc
    io.sr              := pc.status
    io.mach            := mul.mach
    io.macl            := mul.macl
    io.wbus            := m.read
    io.yOverrideEnable := False
    io.yOverride       := 0
  }
}
