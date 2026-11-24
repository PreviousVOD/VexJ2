package j2.core.misc

import j2.core._
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin
import j2.core.udi.J2DebugPort
import spinal.core.fiber.Handle
import spinal.lib.Stream

final class J2TrapPlugin extends FiberPlugin with J2TrapService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val port: J2TrapPort = new J2TrapPort
    val sleeping: Bool   = RegInit(False)
    val inService: Bool  = RegInit(False)
    val halted: Bool     = RegInit(False)
    port.sleeping  := sleeping
    port.inService := inService
    port.halted    := halted
  }
  override def trap: J2TrapPort = allocation.get.port

  val logic: Handle[Logic] = during build new Logic
  class Logic extends Area {
    val debug: J2DebugPort      = host[j2.core.udi.J2DebugService].debug
    val a: Allocation           = allocation.get
    val event: Stream[J2Event]  = host[J2InterruptService].interrupt
    val s: J2SchedulePort       = host[J2ScheduleService].schedule
    val m: J2MemoryPort         = host[J2MemoryService].memory
    val f: J2FetchPort          = host[J2FetchService].fetch
    val d: J2DecodePort         = host[J2DecodeService].decode
    val pc: J2ArchitecturalPort = host[J2ArchitecturalService].architectural
    val internal: Bool          = m.fault || f.fault
    val wake: Bool = !debug.mode && event.valid && (event.payload.command =/= 0 ||
      (!d.maskInterrupt && (event.payload.bypassMask ||
        event.payload.level > pc.status.interruptMask)))
    a.port.internalFault  := internal
    a.port.acceptInternal := internal && d.eventStart && !a.inService
    a.port.enterSleep     := d.control.sleep && !wake && !internal && !debug.wake
    event.ready           := d.eventStart && !internal && !a.inService && !debug.mode && !debug.hold
    when(s.advance && !debug.hold) {
      when(a.port.enterSleep)(a.sleeping := True)
      when(d.systemStart || (d.startInstruction && f.opcode(15 downto 8) === 0xc3))(
        a.inService := True
      )
      when(a.inService && d.control.dispatch && !d.nextIdStall)(a.inService := False)
    }
    when(debug.wake)(a.sleeping                       := False)
    when(a.sleeping && (wake || internal))(a.sleeping := False)
    // A second fault while entering the handler must quiesce until reset.
    when(m.entryFault || f.entryFault)(a.halted := True)
  }
}
