package j2.core.udi

import j2.core._
import j2.core.ppb.J2Ppb
import spinal.core._
import spinal.lib._
import spinal.lib.misc.plugin.FiberPlugin
import j2.bus.apb.Apb4
import spinal.core.fiber.Handle
import scala.language.postfixOps

/** Internal register number used by the normal register-transfer pipeline in ASE mode. */
object J2AsePc {
  val register: Int               = 21
  def matches(opcode: UInt): Bool = opcode === M"0000----100-1011"
}

final class J2DebugPort extends Bundle {
  val hold: Bool           = Bool()
  val mode: Bool           = Bool()
  val resetHold: Bool      = Bool()
  val wake: Bool           = Bool()
  val restart: Bool        = Bool()
  val reload: Bool         = Bool()
  val breakBefore: Bool    = Bool()
  val savedPc: UInt        = UInt(32 bits)
  val redirect: Flow[UInt] = Flow(UInt(32 bits))
  // PC, SR, SP, from least to most significant word. Owners apply this after drain.
  val swap: Flow[Bits] = Flow(Bits(96 bits))
}
trait J2DebugService {
  def debug: J2DebugPort
  def aseMemory: j2.bus.apb.Apb4
  def registers: j2.bus.apb.Apb4
}

/** Hold instruction admission, drain older effects, exchange context and refill fetch. */
final class J2DebugPlugin(enabled: Boolean, idcode: BigInt)
    extends FiberPlugin
    with J2DebugService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val port: J2DebugPort           = new J2DebugPort
    val external: J2ExternalService = host[J2ExternalService]
    val udi: J2Udi                  = if (enabled) external.systemClock(new J2Udi) else null
  }
  override def debug: J2DebugPort = allocation.get.port
  private def transport           = allocation.get.udi
  override def aseMemory: Apb4    = if (enabled) transport.io.aseMemory else null
  override def registers: Apb4    = if (enabled) transport.io.registers else null
  val logic: Handle[Logic]        = during build new Logic
  class Logic extends Area {
    val p: J2DebugPort = debug
    if (!enabled) {
      p.breakBefore := False
      p.savedPc     := 0
      p.hold := False; p.mode := False; p.resetHold := False; p.wake := False; p.reload := False
    }
    p.restart        := False
    p.redirect.valid := False
    p.swap.valid     := False
    if (!enabled) {
      p.redirect.payload := 0
      p.swap.payload := 0
    }
    if (enabled) {
      val u         = transport.io
      val ext       = host[J2ExternalService]
      val d         = host[J2DecodeService].decode
      val s         = host[J2ScheduleService].schedule
      val t         = host[J2TrapService].trap
      val f         = host[J2FetchService].fetch
      val m         = host[J2MemoryService].memory
      val mul       = host[J2MultiplyService].multiply
      val pc        = host[J2ArchitecturalService].architectural
      val r         = host[J2RegisterService].registers
      val state     = Reg(UInt(4 bits)) init 0
      val slots     = Reg(UInt(3 bits)) init 0
      val mode      = RegInit(False)
      val error     = RegInit(False)
      val savedPc   = Reg(UInt(32 bits)) init 0
      val savedSr   = Reg(UInt(32 bits)) init 0
      val savedSp   = Reg(UInt(32 bits)) init 0
      // The vector checks below bound both temporaries to ASE RAM. SP may be one past its end.
      val offsetBits: Int        = log2Up(J2Ppb.aseMemory.size)
      val entryPcHalfwords: UInt = Reg(UInt((offsetBits - 1) bits)) init 0
      val entrySpWords: UInt     = Reg(UInt((offsetBits - 1) bits)) init 0
      val entryPc: UInt = U(J2Ppb.aseMemory.base, 32 bits) + (entryPcHalfwords << 1)
      val entrySp: UInt = U(J2Ppb.aseMemory.base, 32 bits) + (entrySpWords << 2)
      // States: idle, drain, read PC/wait, read SP/wait, save R0/wait,
      // swap/redirect, load first opcode, redirect prefetch, wait prefetch, fatal (15).
      val ubc      = host[j2.core.ubc.J2UbcService]
      val ubcEntry = RegInit(False)
      val slotHit  = RegInit(False)
      val isReturn = mode && f.opcode === 0x004b
      val boundary = d.boundary && !d.delaySlot && !t.inService && !t.internalFault &&
        !t.halted && !f.active
      val idleBoundary = state === 0 && boundary
      // Forced BREAK can wake SLEEP before ID becomes ready. Preserve its vector in that case.
      val appBoundary = idleBoundary && !mode && !t.sleeping && !u.pending &&
        u.imageValid && !u.resetHold
      // A slot executes with its branch. Stop at the resolved destination on the next boundary.
      when(d.delaySlot && u.imageValid && ubc.aseMatches.before.orR)(slotHit := True)
      when(t.internalFault || u.resetHold || !u.imageValid)(slotHit          := False)
      p.breakBefore := appBoundary && f.legal && ubc.aseBeforePc
      val ubcBreak = p.breakBefore || (appBoundary && slotHit)
      val start = ubcBreak || (idleBoundary && ((u.pending && !mode) || isReturn))
      val target = Mux(mode, savedPc, entryPc)
      p.swap.payload := Mux(mode, savedSp, entrySp).asBits ## savedSr.asBits ## (target + 2).asBits
      // The swap sets the architectural PC to target + 2 before the second fetch.
      p.redirect.payload := Mux(state === 10, pc.pc, target)
      p.hold        := state =/= 0 || start
      p.mode        := mode; p.resetHold := u.resetHold
      p.wake        := p.hold || u.pending
      p.reload      := state === 9
      val tap = ext.systemClock(new J2UdiTap(idcode))
      tap.host <> u.host
      if (ext.external.udi != null) {
        val jtag = ext.systemClock(new J2JtagTransport)
        jtag.pins <> ext.external.udi
        jtag.scan <> tap.scan
      } else {
        tap.scan <> ext.external.udiScan
      }
      u.coreReset    := ext.coreReset
      u.mode         := mode; u.entering   := p.hold; u.error    := error || t.halted
      u.accepted     := False
      u.savedPc      := savedPc; u.savedSr := savedSr; u.savedSp := savedSp
      u.access.valid := False
      u.access.payload.offset := 0; u.access.payload.write := False
      p.savedPc               := savedPc
      when(u.contextWrite.valid) {
        switch(u.contextWrite.payload.offset) {
          is(16)(savedPc := u.contextWrite.payload.data.asUInt)
          is(20)(savedSr := u.contextWrite.payload.data.asUInt)
          is(24)(savedSp := u.contextWrite.payload.data.asUInt)
        }
      }
      // The PC move completes in the same EX slot as a register-to-register move.
      // Ordinary flag changes in the monitor leave the application SR snapshot intact.
      when(mode && s.advance) {
        when(s.state.exAction.regWriteZ && !m.fault && s.state.ex.regZ === J2AsePc.register) {
          savedPc := host[J2ExecuteService].execute.zbus
        }
        val srFromRegister = s.state.exMetadata.loadSr && s.state.exAction.srWriteZ && !m.fault
        val srFromMemory   = s.state.wbMetadata.loadSr && s.state.wbAction.srWriteW && m.readValid
        when(srFromRegister || srFromMemory)(savedSr := pc.nextStatus.asUInt)
      }
      when(start) {
        state    := 1; slots := 0
        ubcEntry := ubcBreak; slotHit := False
      }
      when(state === 1) {
        when(s.advance && slots =/= 5)(slots := slots + 1)
        when(slots === 5 && !m.active && !f.active && !m.locked && !mul.busy) {
          when(t.internalFault)(state := 0)
            .elsewhen(mode) {
              when(savedPc(0)) { error := True; state := 15 }
                .otherwise(state := 8)
            } otherwise {
            // Fetch holds the unissued instruction PC throughout the drain.
            savedPc    := f.pc; savedSr := pc.status.asUInt; savedSp := r.sp
            u.accepted := True; state       := 2
          }
        }
      }
      when(state === 2) {
        u.access.valid := True; u.access.payload.offset := Mux(ubcEntry, U(0x24), U(0)).resized
        when(u.access.fire)(state := 3)
      }
      val littleEndian: Bool = host[J2ResetService].reset.littleEndian
      val vectorValue: UInt  = J2Endian.convert(u.response.payload.data, littleEndian).asUInt
      // Only the R0 spill writes data. Vector reads ignore the write-data bus.
      u.access.payload.data := J2Endian.convert(r.r0.asBits, littleEndian)
      when(state === 3 && u.response.valid) {
        when(u.response.payload.error || vectorValue(0) || !J2Ppb.aseMemory.hit(vectorValue)) {
          error := True; state := 15
        } otherwise { entryPcHalfwords := vectorValue(offsetBits - 1 downto 1); state := 4 }
      }
      when(state === 4) {
        u.access.valid := True; u.access.payload.offset := 4
        when(u.access.fire)(state := 5)
      }
      when(state === 5 && u.response.valid) {
        when(
          u.response.payload.error || vectorValue(1 downto 0) =/= 0 ||
            vectorValue <= J2Ppb.aseMemory.base || vectorValue > J2Ppb.aseMemory.base + J2Ppb.aseMemory.size
        ) {
          error := True; state := 15
        } otherwise { entrySpWords := (vectorValue - J2Ppb.aseMemory.base)(offsetBits downto 2); state := 6 }
      }
      when(state === 6) {
        u.access.valid         := True; u.access.payload.offset := 0x40
        u.access.payload.write := True
        when(u.access.fire)(state := 7)
      }
      when(state === 7 && u.response.valid) {
        when(u.response.payload.error) { error := True; state := 15 }
          .otherwise(state := 8)
      }
      when(state === 8) {
        p.swap.valid := True
        p.redirect.valid := True
        mode := !mode; state := 9
      }
      when(state === 9 && f.loaded)(state := 10)
      when(state === 10) {
        p.redirect.valid := True; state := 11
      }
      when(state === 11 && !f.active && f.pending) {
        p.restart := True; state := 0
      }
      if (ext.external.aseMode != null) {
        ext.external.aseMode := mode; ext.external.aseHold  := p.hold
        ext.external.asePc   := savedPc; ext.external.aseSp := savedSp
      }
    }
  }
}
