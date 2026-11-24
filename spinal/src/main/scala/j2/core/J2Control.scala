package j2.core

import spinal.core._
import spinal.lib._
import scala.language.postfixOps

final class J2Event extends Bundle {
  val command: UInt    = UInt(2 bits)
  val vector: UInt     = UInt(8 bits)
  val level: UInt      = UInt(4 bits)
  val bypassMask: Bool = Bool()
}

object J2AluXSelect extends SpinalEnum {
  val XBUS: E  = newElement()
  val FC: E    = newElement()
  val ROTCL: E = newElement()
  val ZERO: E  = newElement()
}

object J2AluYSelect extends SpinalEnum {
  val YBUS: E = newElement()
  val IMM: E  = newElement()
  val R0: E   = newElement()
}

object J2AluManip extends SpinalEnum {
  val SET_BIT_7: E    = newElement()
  val EXTEND_SBYTE: E = newElement()
  val EXTEND_SWORD: E = newElement()
  val EXTEND_UBYTE: E = newElement()
  val EXTEND_UWORD: E = newElement()
  val EXTRACT: E      = newElement()
  val SWAP_WORD: E    = newElement()
  val SWAP_BYTE: E    = newElement()
}

object J2ArithFunc extends SpinalEnum {
  val ADD: E = newElement()
  val SUB: E = newElement()
}

object J2ArithSrFunc extends SpinalEnum {
  val ZERO: E          = newElement()
  val OVERUNDERFLOW: E = newElement()
  val UGRTER: E        = newElement()
  val UGRTER_EQ: E     = newElement()
  val SGRTER_EQ: E     = newElement()
  val SGRTER: E        = newElement()
  val DIV1: E          = newElement()
  val DIV0S: E         = newElement()
}

object J2LogicFunc extends SpinalEnum {
  val LOGIC_OR: E  = newElement()
  val LOGIC_XOR: E = newElement()
  val LOGIC_AND: E = newElement()
  val LOGIC_NOT: E = newElement()
}

object J2LogicSrFunc extends SpinalEnum {
  val ZERO: E    = newElement()
  val BYTE_EQ: E = newElement()
}

object J2ShiftFunc extends SpinalEnum {
  val LOGIC: E  = newElement()
  val ARITH: E  = newElement()
  val ROTC: E   = newElement()
  val ROTATE: E = newElement()
}

object J2MemSize extends SpinalEnum {
  val BYTE: E = newElement()
  val WORD: E = newElement()
  val LONG: E = newElement()
}

object J2XBusSelect extends SpinalEnum {
  val IMM: E = newElement()
  val REG: E = newElement()
  val PC: E  = newElement()
}

object J2YBusSelect extends SpinalEnum {
  val IMM: E  = newElement()
  val REG: E  = newElement()
  val MACH: E = newElement()
  val MACL: E = newElement()
  val PC: E   = newElement()
  val SR: E   = newElement()
}

object J2ZBusSelect extends SpinalEnum {
  val ARITH: E = newElement()
  val LOGIC: E = newElement()
  val SHIFT: E = newElement()
  val MANIP: E = newElement()
  val YBUS: E  = newElement()
  val WBUS: E  = newElement()
}

object J2MemAddrSelect extends SpinalEnum {
  val XBUS: E = newElement()
  val YBUS: E = newElement()
  val ZBUS: E = newElement()
}

object J2MemWdataSelect extends SpinalEnum {
  val ZBUS: E = newElement()
  val YBUS: E = newElement()
}

object J2MacSelect1 extends SpinalEnum {
  val XBUS: E = newElement()
  val ZBUS: E = newElement()
  val WBUS: E = newElement()
}

object J2MacSelect2 extends SpinalEnum {
  val YBUS: E = newElement()
  val ZBUS: E = newElement()
  val WBUS: E = newElement()
}

object J2SrSelect extends SpinalEnum {
  val PREV: E     = newElement()
  val WBUS: E     = newElement()
  val ZBUS: E     = newElement()
  val DIV0U: E    = newElement()
  val ARITH: E    = newElement()
  val LOGIC: E    = newElement()
  val INT_MASK: E = newElement()
  val SET_T: E    = newElement()
}

object J2TSelect extends SpinalEnum {
  val CLEAR: E = newElement()
  val SET: E   = newElement()
  val SHIFT: E = newElement()
  val CARRY: E = newElement()
}

object J2MultiplyCommand extends SpinalEnum {
  val NOP: E    = newElement()
  val DMULSL: E = newElement()
  val DMULUL: E = newElement()
  val MACL: E   = newElement()
  val MACW: E   = newElement()
  val MULL: E   = newElement()
  val MULSW: E  = newElement()
  val MULUW: E  = newElement()
}

final class J2ExControl extends Bundle {
  val immediate: UInt          = UInt(32 bits)
  val xSelect: J2XBusSelect.C  = J2XBusSelect()
  val ySelect: J2YBusSelect.C  = J2YBusSelect()
  val regZ: UInt               = UInt(5 bits)
  val regX: UInt               = UInt(5 bits)
  val regY: UInt               = UInt(5 bits)
  val manip: J2AluManip.C      = J2AluManip()
  val aluX: J2AluXSelect.C     = J2AluXSelect()
  val aluY: J2AluYSelect.C     = J2AluYSelect()
  val arithFunc: J2ArithFunc.C = J2ArithFunc()
  val arithCarry: Bool         = Bool()
  val arithSr: J2ArithSrFunc.C = J2ArithSrFunc()
  val logicFunc: J2LogicFunc.C = J2LogicFunc()
  val logicSr: J2LogicSrFunc.C = J2LogicSrFunc()
  val macBusy: Bool            = Bool()
  val memoryWrite: Bool        = Bool()
  val memoryLock: Bool         = Bool()
  val memorySize: J2MemSize.C  = J2MemSize()
}

final class J2ExStallControl extends Bundle {
  val pcWriteZ: Bool                       = Bool()
  val srWriteZ: Bool                       = Bool()
  val memoryIssue: Bool                    = Bool()
  val prWritePc: Bool                      = Bool()
  val zSelect: J2ZBusSelect.C              = J2ZBusSelect()
  val srSelect: J2SrSelect.C               = J2SrSelect()
  val tSelect: J2TSelect.C                 = J2TSelect()
  val memoryAddress: J2MemAddrSelect.C     = J2MemAddrSelect()
  val memoryWriteData: J2MemWdataSelect.C  = J2MemWdataSelect()
  val regWriteZ: Bool                      = Bool()
  val machWrite: Bool                      = Bool()
  val maclWrite: Bool                      = Bool()
  val shift: J2ShiftFunc.C                 = J2ShiftFunc()
  val multiplyStart: Bool                  = Bool()
  val multiplyCommand: J2MultiplyCommand.C = J2MultiplyCommand()
  val macSelect1: J2MacSelect1.C           = J2MacSelect1()
  val macSelect2: J2MacSelect2.C           = J2MacSelect2()
}

final class J2WbControl extends Bundle {
  val regW: UInt    = UInt(5 bits)
  val macBusy: Bool = Bool()
}

final class J2WbStallControl extends Bundle {
  val multiplyStart: Bool                  = Bool()
  val machWrite: Bool                      = Bool()
  val maclWrite: Bool                      = Bool()
  val regWriteW: Bool                      = Bool()
  val srWriteW: Bool                       = Bool()
  val macSelect1: J2MacSelect1.C           = J2MacSelect1()
  val macSelect2: J2MacSelect2.C           = J2MacSelect2()
  val multiplyCommand: J2MultiplyCommand.C = J2MultiplyCommand()
}

final class J2IdControl extends Bundle {
  val incrementPc: Bool        = Bool()
  val instructionIssue: Bool   = Bool()
  val instructionAddress: Bool = Bool()
}

final class J2MicrocodeControl extends Bundle {
  val ex: J2ExControl             = new J2ExControl
  val exStall: J2ExStallControl   = new J2ExStallControl
  val wb: J2WbControl             = new J2WbControl
  val wbStall: J2WbStallControl   = new J2WbStallControl
  val id: J2IdControl             = new J2IdControl
  val sleep: Bool                 = Bool()
  val maskInterruptNext: Bool     = Bool()
  val macStallSense: Bool         = Bool()
  val macSLatch: Bool             = Bool()
  val interruptLevelCapture: Bool = Bool()
  val eventAcknowledge: Bool      = Bool()
  val dispatch: Bool              = Bool()
  val delayJump: Bool             = Bool()
  val debug: Bool                 = Bool()
}
