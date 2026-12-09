package j2.core

import spinal.core._
import spinal.lib._
import j2.bus.J2Ahb
import j2.core.microcode.J2Operation
import j2.bus.ahb5.Ahb5Master
import j2.core.udi.{J2UdiPins, J2UdiScan, UdiTransport}
import j2.core.ubc.J2UbcDataAccess
import scala.language.postfixOps

object J2CoreConfig {
  val defaultUdiIdcode: BigInt = 0x04a3200fL
}

final case class J2CoreConfig(
    exposeDebug: Boolean = true,
    interruptCount: Int = 6,
    eventInjection: Boolean = false,
    instructionMasterId: Int = 0,
    dataMasterId: Int = 1,
    coreId: Int = 0,
    coreCount: Int = 1,
    udiEnabled: Boolean = false,
    udiIdcode: BigInt = J2CoreConfig.defaultUdiIdcode,
    udiTransport: UdiTransport = UdiTransport.Jtag
) {
  require(
    udiIdcode > 0 && udiIdcode < 0xffffffffL && udiIdcode.testBit(0),
    "UDI IDCODE must be an odd 32-bit value other than the JTAG end-of-chain marker 0xffffffff"
  )
  require(coreCount >= 1 && coreCount <= 65535 && coreId >= 0 && coreId < coreCount)
  private val limit = 1 << J2Ahb.config.masterWidth
  require(instructionMasterId >= 0 && instructionMasterId < limit)
  require(dataMasterId >= 0 && dataMasterId < limit)
  require(instructionMasterId != dataMasterId, "I/D managers need distinct identities")
  require(
    !udiEnabled || (instructionMasterId != 15 && dataMasterId != 15),
    "UDI reserves private manager ID 15"
  )
}

final class J2CoreIo(config: J2CoreConfig) extends Bundle {
  // Identical on every CPU. Board wiring chooses reset holds and vector-table addresses.
  val aseMode: Bool      = if (config.udiEnabled && config.exposeDebug) out Bool () else null
  val aseHold: Bool      = if (config.udiEnabled && config.exposeDebug) out Bool () else null
  val asePc: UInt        = if (config.udiEnabled && config.exposeDebug) out UInt (32 bits) else null
  val aseSp: UInt        = if (config.udiEnabled && config.exposeDebug) out UInt (32 bits) else null
  val udi: J2UdiPins     = if (config.udiEnabled && config.udiTransport == UdiTransport.Jtag) slave(J2UdiPins()) else null
  val udiScan: J2UdiScan = if (config.udiEnabled && config.udiTransport == UdiTransport.Tunneled) slave(J2UdiScan()) else null
  val littleEndian: Bool = in Bool ()
  val resetRequest: Bool = in Bool ()
  val resetVector: UInt  = in UInt (32 bits)
  val ibus: Ahb5Master   = master(J2Ahb.manager())
  val dbus: Ahb5Master   = master(J2Ahb.manager())
  val interrupts: Bits   = in Bits (config.interruptCount bits)
  val nmi: Bool          = in Bool ()
  val event: Stream[J2Event]  = if (config.eventInjection) slave(Stream(new J2Event)) else null
  val eventAck: Bool          = if (config.eventInjection) out Bool () else null
  val pc: UInt                = if (config.exposeDebug) out UInt (32 bits) else null
  val sr: UInt                = if (config.exposeDebug) out UInt (32 bits) else null
  val sleep: Bool             = if (config.exposeDebug) out Bool () else null
  val retired: Bool           = if (config.exposeDebug) out Bool () else null
  val illegal: Bool           = if (config.exposeDebug) out Bool () else null
  val debugBreak: Bool        = if (config.exposeDebug) out Bool () else null
  val debugState: UInt        = if (config.exposeDebug) out UInt (3 bits) else null
  val debugOpcode: UInt       = if (config.exposeDebug) out UInt (16 bits) else null
  val debugSlotIllegal: Bool  = if (config.exposeDebug) out Bool () else null
  val debugEventPending: Bool = if (config.exposeDebug) out Bool () else null
}

// Services publish wires, never the owning plugin's registers or child components.
trait J2ExternalService {
  def external: J2CoreIo
  def systemClock: ClockDomain
  def coreReset: Bool
}

/** Convert between architectural byte order and the physical little-endian bus lanes. */
object J2Endian {
  def convert(value: Bits, littleEndian: Bool): Bits = {
    val swapped = (0 until value.getWidth by 8).map(bit => value(bit, 8 bits)).reduce(_ ## _)
    Mux(littleEndian, value, swapped)
  }
}

final class J2ResetPort extends Bundle {
  val littleEndian: Bool = Bool()
  val request: Bool      = Bool()
  val ready: Bool        = Bool()
  val vector: UInt       = UInt(32 bits)
}
trait J2ResetService { def reset: J2ResetPort }
trait J2CoreBusService {
  def instructionBus: j2.bus.ahb5.Ahb5Master
  def dataBus: j2.bus.ahb5.Ahb5Master
}
trait J2InterruptService {
  def interrupt: Stream[J2Event]
  def registers: j2.bus.apb.Apb4
}
trait J2FetchService { def fetch: J2FetchPort }
trait J2MemoryService { def memory: J2MemoryPort }
trait J2DecodeService { def decode: J2DecodePort }
trait J2ScheduleService { def schedule: J2SchedulePort }
trait J2ExecuteService { def execute: J2ExecutePort }
trait J2RegisterService { def registers: J2RegisterPort }
trait J2MultiplyService { def multiply: J2MultiplyPort }
trait J2ArchitecturalService { def architectural: J2ArchitecturalPort }
trait J2TrapService { def trap: J2TrapPort }

final class J2FetchPort extends Bundle {
  val opcode: UInt           = UInt(16 bits)
  val predecodeAddress: UInt = UInt(8 bits)
  val firstLine: UInt        = UInt(72 bits)
  val legal: Bool            = Bool()
  val delaySlotIllegal: Bool = Bool()
  val pc: UInt               = UInt(32 bits)
  val active: Bool           = Bool()
  val pending: Bool          = Bool()
  val loaded: Bool           = Bool()
  val fault: Bool            = Bool()
  val entryFault: Bool       = Bool()
  val issued: Bool           = Bool()
  val faultPc: UInt          = UInt(32 bits)
}
final class J2MemoryPort extends Bundle {
  val completed: Flow[J2UbcDataAccess] = Flow(J2UbcDataAccess())
  val read: UInt                       = UInt(32 bits)
  val readValid: Bool                  = Bool()
  val active: Bool                     = Bool()
  val fault: Bool                      = Bool()
  val entryFault: Bool                 = Bool()
  val issued: Bool                     = Bool()
  val locked: Bool                     = Bool()
  val faultPc: UInt                    = UInt(32 bits)
}
final class J2DecodePort extends Bundle {
  val boundary: Bool              = Bool()
  val ready: Bool                 = Bool()
  val control: J2MicrocodeControl = new J2MicrocodeControl
  val operation: J2Operation      = new J2Operation
  val nextIdStall: Bool           = Bool()
  val instructionIssue: Bool      = Bool()
  val instructionAddress: Bool    = Bool()
  val incrementPc: Bool           = Bool()
  val eventAck: Bool              = Bool()
  val eventStart: Bool            = Bool()
  val systemStart: Bool           = Bool()
  val maskInterrupt: Bool         = Bool()
  val delaySlot: Bool             = Bool()
  val startInstruction: Bool      = Bool()
  val interruptLevel: UInt        = UInt(4 bits)
  val legal: Bool                 = Bool()
  val delaySlotIllegal: Bool      = Bool()
}
final class J2InstructionMetadata extends Bundle {
  val pc: UInt       = UInt(32 bits)
  val resumePc: UInt = UInt(32 bits)
  val loadSr: Bool   = Bool()
}
final class J2SchedulePort extends Bundle {
  val advance: Bool          = Bool()
  val state: J2PipelineState = new J2PipelineState
}
final class J2RegisterPort extends Bundle {
  val x: UInt  = UInt(32 bits)
  val y: UInt  = UInt(32 bits)
  val r0: UInt = UInt(32 bits)
  val sp: UInt = UInt(32 bits)
}
final class J2ExecutePort extends Bundle {
  val xbus: UInt             = UInt(32 bits)
  val ybus: UInt             = UInt(32 bits)
  val zbus: UInt             = UInt(32 bits)
  val memoryAddress: UInt    = UInt(32 bits)
  val memoryWriteData: UInt  = UInt(32 bits)
  val arithmeticResult: UInt = UInt(33 bits)
  val arithmeticSr: J2Status = new J2Status
  val logicSr: J2Status      = new J2Status
  val shiftT: Bool           = Bool()
}
final class J2MultiplyPort extends Bundle {
  val busy: Bool    = Bool()
  val blocked: Bool = Bool()
  val mach: UInt    = UInt(32 bits)
  val macl: UInt    = UInt(32 bits)
}
final class J2ArchitecturalPort extends Bundle {
  val pc: UInt                        = UInt(32 bits)
  val sequentialPc: UInt              = UInt(32 bits)
  val status: J2Status                = new J2Status
  val nextStatus: J2Status            = new J2Status
  val metadata: J2InstructionMetadata = new J2InstructionMetadata
}
final class J2TrapPort extends Bundle {
  val sleeping: Bool       = Bool()
  val halted: Bool         = Bool()
  val inService: Bool      = Bool()
  val internalFault: Bool  = Bool()
  val acceptInternal: Bool = Bool()
  val enterSleep: Bool     = Bool()
}
