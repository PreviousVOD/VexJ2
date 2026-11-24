package j2.core.decode

import j2.core.microcode._
import j2.core._
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin
import j2.core.udi.J2DebugPort
import spinal.core.fiber.Handle
import spinal.lib.Stream
import scala.language.postfixOps

final class J2DecodePlugin(udiEnabled: Boolean = false) extends FiberPlugin with J2DecodeService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val port: J2DecodePort          = new J2DecodePort
    val sequencer: J2Microsequencer = new J2Microsequencer
    val rom: J2MicrocodeRom         = new J2MicrocodeRom
    val table: J2MicrocodeTable     = new J2MicrocodeTable
    val romValid: Bool              = RegInit(False)
    val romAddress: UInt            = RegInit(U(0, 8 bits))
    port.boundary           := sequencer.io.boundary
    port.control            := table.io.control
    port.operation          := sequencer.io.operation
    port.nextIdStall        := sequencer.io.nextIdStall
    port.instructionIssue   := sequencer.io.instructionIssue
    port.instructionAddress := sequencer.io.instructionAddress
    port.incrementPc        := sequencer.io.incrementPc
    port.eventAck           := sequencer.io.eventAck
    port.eventStart         := sequencer.io.eventStart
    port.systemStart        := sequencer.io.systemStart
    port.maskInterrupt      := sequencer.io.maskInterrupt
    port.delaySlot          := sequencer.io.delaySlot
    port.startInstruction   := sequencer.io.startInstruction
    port.interruptLevel     := sequencer.io.interruptLevel
  }
  override def decode: J2DecodePort = allocation.get.port

  val logic: Handle[Logic] = during build new Logic
  class Logic extends Area {
    val debug: J2DebugPort      = host[j2.core.udi.J2DebugService].debug
    val a: Allocation           = allocation.get
    val f: J2FetchPort          = host[J2FetchService].fetch
    val s: J2SchedulePort       = host[J2ScheduleService].schedule
    val pc: J2ArchitecturalPort = host[J2ArchitecturalService].architectural
    val t: J2TrapPort           = host[J2TrapService].trap
    val mul: J2MultiplyPort     = host[J2MultiplyService].multiply
    val event: Stream[J2Event]  = host[J2InterruptService].interrupt
    val hazards: J2Hazards      = new J2Hazards
    hazards.io.ex            := a.port.control.ex
    hazards.io.exStall       := a.table.io.control.exStall
    hazards.io.state         := s.state
    hazards.io.macStallSense := a.table.io.control.macStallSense
    hazards.io.macBusy       := mul.busy
    a.rom.io.clk             := ClockDomain.current.readClockWire
    val q: a.sequencer.Io     = a.sequencer.io
    val c: J2MicrocodeControl = a.table.io.control
    a.rom.io.address := q.prefetchAddress
    a.rom.io.enable  := !a.romValid || a.romAddress =/= q.prefetchAddress
    when(a.rom.io.enable) {
      a.romValid   := True
      a.romAddress := q.prefetchAddress
    }
    a.port.ready            := q.directValid || (a.romValid && a.romAddress === q.operation.address)
    a.table.io.line         := Mux(q.directValid, q.directLine, a.rom.io.line)
    a.table.io.opcode       := a.sequencer.io.operation.code
    a.table.io.tBcc         := pc.nextStatus.t
    a.table.io.nextIdStall  := a.sequencer.io.nextIdStall
    a.port.legal            := f.legal
    a.port.delaySlotIllegal := f.delaySlotIllegal
    q.instructionLine       := f.firstLine
    q.slot                  := s.advance && !debug.hold
    q.restart               := debug.restart
    q.dispatch              := c.dispatch
    q.delayJump             := c.delayJump
    q.eventAcknowledge      := c.eventAcknowledge
    q.instruction           := f.opcode
    q.predecodeAddress      := f.predecodeAddress
    q.illegalInstruction    := !f.active && !f.legal && !(debug.mode && f.opcode === 0x004b)
    q.illegalDelaySlot := !f.active && (f.delaySlotIllegal || (debug.mode && f.opcode === 0x004b))
    q.instructionStall := False
    q.registerConflict := hazards.io.registerConflict
    q.macStall         := hazards.io.macStall
    q.interruptBits    := pc.status.interruptMask
    q.interruptLevelCapture := c.interruptLevelCapture
    q.maskInterruptNext     := c.maskInterruptNext
    q.enterDebug            := False
    q.debug                 := c.debug
    q.eventValid := !t.inService && ((event.valid && !debug.mode && !debug.hold) || t.internalFault)
    q.eventCommand    := Mux(t.internalFault, U(1, 2 bits), event.payload.command)
    q.eventVector     := Mux(t.internalFault, U(9, 8 bits), event.payload.vector)
    q.eventLevel      := Mux(t.internalFault, pc.status.interruptMask, event.payload.level)
    q.eventBypassMask := event.payload.bypassMask
    q.id              := c.id
    if (udiEnabled) {
      val op = q.operation
      when(debug.mode && !op.system && j2.core.udi.J2AsePc.matches(op.code)) {
        val gpr   = op.code(11 downto 8).resize(5)
        val saved = U(j2.core.udi.J2AsePc.register, 5 bits)
        a.port.control.ex.regY := Mux(op.code(4), saved, gpr)
        a.port.control.ex.regZ := Mux(op.code(4), gpr, saved)
      }
    }
  }
}
