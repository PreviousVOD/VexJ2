package j2.core.misc

import j2.core._
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin
import j2.core.udi.J2DebugPort
import spinal.core.fiber.Handle
import scala.language.postfixOps

final class J2ArchitecturalPlugin extends FiberPlugin with J2ArchitecturalService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val port: J2ArchitecturalPort = new J2ArchitecturalPort
    val pc: UInt                  = RegInit(U(0, 32 bits))
    val status: J2Status          = Reg(new J2Status)
    val operationResumePc: UInt   = RegInit(U(0, 32 bits))
    val operationPc: UInt         = RegInit(U(0, 32 bits))
    port.pc           := pc
    port.sequentialPc := pc + 2
    port.status       := status
  }
  override def architectural: J2ArchitecturalPort = allocation.get.port

  val logic: Handle[Logic] = during build new Logic
  class Logic extends Area {
    val debug: J2DebugPort   = host[j2.core.udi.J2DebugService].debug
    val a: Allocation        = allocation.get
    val nextStatus: J2Status = a.port.nextStatus
    val s: J2SchedulePort    = host[J2ScheduleService].schedule
    val m: J2MemoryPort      = host[J2MemoryService].memory
    val f: J2FetchPort       = host[J2FetchService].fetch
    val d: J2DecodePort      = host[J2DecodeService].decode
    val e: J2ExecutePort     = host[J2ExecuteService].execute
    val t: J2TrapPort        = host[J2TrapService].trap
    nextStatus := a.status
    val srSelect: J2SrSelect.C = Mux(
      s.state.wbAction.srWriteW && m.readValid,
      J2SrSelect.WBUS,
      Mux(m.fault, J2SrSelect.PREV, s.state.exAction.srSelect)
    )

    switch(srSelect) {
      is(J2SrSelect.WBUS) {
        nextStatus := J2Status.fromUInt(m.read)
      }
      is(J2SrSelect.ZBUS) {
        nextStatus := J2Status.fromUInt(e.zbus)
      }
      is(J2SrSelect.DIV0U) {
        nextStatus.m := False
        nextStatus.q := False
        nextStatus.t := False
      }
      is(J2SrSelect.ARITH) {
        nextStatus := e.arithmeticSr
      }
      is(J2SrSelect.LOGIC) {
        nextStatus := e.logicSr
      }
      is(J2SrSelect.INT_MASK) {
        nextStatus.interruptMask := d.interruptLevel
      }
      is(J2SrSelect.SET_T) {
        switch(s.state.exAction.tSelect) {
          is(J2TSelect.CLEAR)(nextStatus.t := False)
          is(J2TSelect.SET)(nextStatus.t   := True)
          is(J2TSelect.SHIFT)(nextStatus.t := e.shiftT)
          is(J2TSelect.CARRY)(nextStatus.t := e.arithmeticResult(32))
        }
      }
      default {}
    }

    // Architectural addresses remain distinct from the speculative microcode PC.
    val resumePc: UInt = Mux(d.delaySlot, Mux(s.state.exAction.pcWriteZ, e.zbus, a.pc), f.pc + 2)
    a.port.metadata.resumePc := Mux(d.startInstruction, resumePc, a.operationResumePc)
    // RTE also writes SR from memory. Only an explicit LDC updates the ASE return SR.
    val srOpcode: UInt = d.operation.code & U(0xf0ff, 16 bits)
    a.port.metadata.loadSr := !d.operation.system && (srOpcode === 0x4007 || srOpcode === 0x400e)
    a.port.metadata.pc     := Mux(d.startInstruction, f.pc, a.operationPc)
    when(s.advance) {
      when(d.startInstruction && !debug.hold) {
        a.operationResumePc := resumePc
        a.operationPc       := f.pc
      }
      when(s.state.exAction.pcWriteZ && !m.fault) {
        a.pc := e.zbus
      } elsewhen (d.incrementPc && !debug.hold) {
        a.pc := a.port.sequentialPc
      }
      a.status := nextStatus
      when(t.acceptInternal) {
        // ERROR microcode subtracts two in its first EX slot.
        a.pc := Mux(m.fault, m.faultPc, f.faultPc) + 2
      }
    }
    when(debug.swap.valid) {
      a.pc     := debug.swap.payload(31 downto 0).asUInt
      a.status := J2Status.fromUInt(debug.swap.payload(63 downto 32).asUInt)
    }
    when(ClockDomain.current.isResetActive) {
      a.status.t             := False
      a.status.s             := False
      a.status.q             := False
      a.status.m             := False
      a.status.interruptMask := 0xf
    }
  }
}
