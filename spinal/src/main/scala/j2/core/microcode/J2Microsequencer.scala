package j2.core.microcode

import j2.core.J2IdControl
import spinal.core._
import scala.language.postfixOps

final class J2Operation extends Bundle {
  val system: Bool  = Bool()
  val code: UInt    = UInt(16 bits)
  val address: UInt = UInt(8 bits)
}

final class J2Microsequencer extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val restart: Bool               = in Bool () default (False)
    val boundary: Bool              = out Bool ()
    val slot: Bool                  = in Bool ()
    val dispatch: Bool              = in Bool ()
    val delayJump: Bool             = in Bool ()
    val eventAcknowledge: Bool      = in Bool ()
    val instruction: UInt           = in UInt (16 bits)
    val predecodeAddress: UInt      = in UInt (8 bits)
    val instructionLine: UInt       = in UInt (72 bits)
    val illegalInstruction: Bool    = in Bool ()
    val illegalDelaySlot: Bool      = in Bool ()
    val instructionStall: Bool      = in Bool ()
    val registerConflict: Bool      = in Bool ()
    val macStall: Bool              = in Bool ()
    val interruptBits: UInt         = in UInt (4 bits)
    val interruptLevelCapture: Bool = in Bool ()
    val maskInterruptNext: Bool     = in Bool ()
    val enterDebug: Bool            = in Bool ()
    val debug: Bool                 = in Bool ()
    val eventValid: Bool            = in Bool ()
    val eventCommand: UInt          = in UInt (2 bits)
    val eventVector: UInt           = in UInt (8 bits)
    val eventLevel: UInt            = in UInt (4 bits)
    val eventBypassMask: Bool       = in Bool ()
    val id: J2IdControl             = in(new J2IdControl)

    val operation: J2Operation   = out(new J2Operation)
    val directLine: UInt         = out UInt (72 bits)
    val directValid: Bool        = out Bool ()
    val prefetchAddress: UInt    = out UInt (8 bits)
    val eventAck: Bool           = out Bool ()
    val eventStart: Bool         = out Bool ()
    val systemStart: Bool        = out Bool ()
    val instructionIssue: Bool   = out Bool ()
    val instructionAddress: Bool = out Bool ()
    val interruptLevel: UInt     = out UInt (4 bits)
    val incrementPc: Bool        = out Bool ()
    val nextIdStall: Bool        = out Bool ()
    val maskInterrupt: Bool      = out Bool ()
    val delaySlot: Bool          = out Bool ()
    val startInstruction: Bool   = out Bool ()
  }

  private val maskInterruptReg        = RegInit(False)
  private val delaySlotReg            = RegInit(False)
  private val idStall                 = RegInit(False)
  private val instructionSequenceZero = RegInit(False)
  private val interruptLevelReg       = RegInit(U(0, 4 bits))
  private val operationReg            = Reg(new J2Operation)
  operationReg.system init True
  operationReg.code init 0x0300
  operationReg.address init 0xda

  private val firstLineReg         = RegInit(U(0, 72 bits))
  private val firstAddressReg      = RegInit(U(0, 8 bits))
  private val selectingInstruction = !idStall && instructionSequenceZero
  io.boundary := selectingInstruction
  private val firstLine    = Mux(selectingInstruction, io.instructionLine, firstLineReg)
  private val firstAddress = Mux(selectingInstruction, io.predecodeAddress, firstAddressReg)

  private val normalOperation = new J2Operation
  normalOperation.system  := False
  normalOperation.code    := io.instruction
  normalOperation.address := io.predecodeAddress

  private val nextOperation = new J2Operation
  nextOperation := normalOperation

  private def setSystemOperation(code: UInt, address: UInt): Unit = {
    nextOperation.system  := True
    nextOperation.code    := code.resize(16)
    nextOperation.address := address
  }

  private val interruptAccepted =
    !maskInterruptReg && ((io.interruptBits < io.eventLevel) || io.eventBypassMask)
  private val eventAccepted =
    !delaySlotReg && io.eventValid &&
      ((io.eventCommand === 0 && interruptAccepted) || io.eventCommand =/= 0)

  private val eventChosen = Bool()
  eventChosen := False
  // SH7125 table 5.1: instruction exceptions precede maskable/NMI interrupts.
  // An older bus fault (command 1) is supplied by the core before younger decode.
  private val instructionException = io.illegalInstruction ||
    (delaySlotReg && io.illegalDelaySlot) || io.instruction(15 downto 8) === 0xc3
  when(eventAccepted && (io.eventCommand =/= 0 || !instructionException)) {
    eventChosen := True
    val systemCode = io.eventCommand.mux(
      0 -> U(0, 4 bits),
      1 -> U(1, 4 bits),
      2 -> U(2, 4 bits),
      3 -> U(3, 4 bits)
    )
    val address = io.eventCommand.mux(
      0 -> U(0xe0, 8 bits),
      1 -> U(0xe9, 8 bits),
      2 -> U(0xf2, 8 bits),
      3 -> U(0xd9, 8 bits)
    )
    setSystemOperation(Cat(U(0, 4 bits), systemCode, io.eventVector).asUInt, address)
  } elsewhen (delaySlotReg && (io.illegalDelaySlot || io.illegalInstruction)) {
    // The vector-fetch microstep uses code[7:0] as the vector number.
    setSystemOperation(0x0606, 0xd1)
  } elsewhen (io.illegalInstruction) {
    setSystemOperation(0x0704, 0xc9)
  } elsewhen (!delaySlotReg && io.enterDebug) {
    setSystemOperation(0x0200, 0xf2)
  }

  io.nextIdStall        := io.registerConflict || io.instructionStall || io.macStall
  io.incrementPc        := io.id.incrementPc && !io.nextIdStall
  io.instructionIssue   := io.id.instructionIssue && !io.registerConflict && !io.macStall
  io.instructionAddress := io.id.instructionAddress
  io.maskInterrupt      := maskInterruptReg
  io.delaySlot          := delaySlotReg
  // Capture metadata when selecting the instruction, even if its first
  // microstep stalls. On retry idStall selects operationReg, not nextOperation.
  io.startInstruction := !idStall && instructionSequenceZero && !nextOperation.system
  io.interruptLevel   := interruptLevelReg
  io.eventStart       := io.slot && selectingInstruction && eventChosen
  io.systemStart      := io.slot && selectingInstruction && nextOperation.system
  io.eventAck := io.slot &&
    (io.eventAcknowledge || (io.eventValid && io.eventCommand === 2 && io.debug))

  private val selectedOperation = new J2Operation
  selectedOperation := operationReg
  when(!idStall && instructionSequenceZero) {
    selectedOperation := nextOperation
  }

  private val advancedOperation = new J2Operation
  advancedOperation := selectedOperation
  when(!io.nextIdStall) {
    advancedOperation.address := selectedOperation.address + 1
  }

  // Continuation reads launch on the edge that accepts the preceding microstep.
  // A hazard retry keeps its address. Read ahead even on dispatch: that response
  // is harmless if unused, and this keeps forwarded branch T off the ROM inputs.
  io.prefetchAddress := selectedOperation.address
  when(io.slot && !io.nextIdStall) {
    io.prefetchAddress := advancedOperation.address
  }
  io.directLine  := firstLine
  io.directValid := !selectedOperation.system && selectedOperation.address === firstAddress

  when(io.slot) {
    when(selectingInstruction) {
      firstLineReg    := io.instructionLine
      firstAddressReg := io.predecodeAddress
    }
    maskInterruptReg := io.maskInterruptNext
    // Capture with the vector on first selection, even when that microstep retries.
    // Repeated E0 cycles must not replace the accepted level with a newer candidate.
    when(io.eventStart)(interruptLevelReg := io.eventLevel)
    operationReg := advancedOperation
    idStall      := io.nextIdStall
    when(!io.nextIdStall) {
      delaySlotReg            := io.delayJump
      instructionSequenceZero := io.dispatch
    }
  }

  when(idStall || !instructionSequenceZero) {
    io.operation := operationReg
  } otherwise {
    io.operation := nextOperation
  }

  when(io.restart) {
    idStall                 := False
    instructionSequenceZero := True
    delaySlotReg            := False
    maskInterruptReg        := False
  }

  when(ClockDomain.current.isResetActive) {
    maskInterruptReg        := False
    delaySlotReg            := False
    idStall                 := False
    instructionSequenceZero := False
    interruptLevelReg       := 0
    operationReg.system     := True
    operationReg.code       := 0x0300
    operationReg.address    := 0xda
  }
}
