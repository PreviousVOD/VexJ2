package j2.core.schedule

import j2.core._
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin
import spinal.core.fiber.{Handle, Retainer, RetainerHold}

/** The builder is the only consumer of this construction-time service. */
trait J2PipelineService { def buildPipeline(): Unit }

final class J2PipelineBuilderPlugin extends FiberPlugin {
  val elaborationLock: Retainer = Retainer()
  val logic: Handle[Area] = during build new Area {
    elaborationLock.await()
    host[J2PipelineService].buildPipeline()
  }
}

final class J2SchedulePlugin extends FiberPlugin with J2ScheduleService with J2PipelineService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val port: J2SchedulePort            = new J2SchedulePort
    val ready: Bool                     = RegInit(False)
    val advance: Bool                   = Bool()
    val control: J2MicrocodeControl     = new J2MicrocodeControl
    val metadata: J2InstructionMetadata = new J2InstructionMetadata
    val memoryRequest: J2MemoryRequest  = new J2MemoryRequest
    val nextIdStall: Bool               = Bool()
    val cancelExWriteback: Bool         = Bool()
    val graph: J2PipelineLogic = new J2PipelineLogic(
      advance,
      nextIdStall,
      cancelExWriteback,
      control.ex,
      control.exStall,
      control.wb,
      control.wbStall,
      metadata,
      memoryRequest
    )
    port.advance := advance
    port.state   := graph.state
  }
  override def schedule: J2SchedulePort = allocation.get.port
  override def buildPipeline(): Unit    = allocation.get.graph.build()

  val logic: Handle[Logic] = during setup new Logic
  class Logic extends Area {
    val builderLock: RetainerHold = host[J2PipelineBuilderPlugin].elaborationLock()
    awaitBuild()
    val a: Allocation           = allocation.get
    val d: J2DecodePort         = host[J2DecodeService].decode
    val f: J2FetchPort          = host[J2FetchService].fetch
    val mul: J2MultiplyPort     = host[J2MultiplyService].multiply
    val m: J2MemoryPort         = host[J2MemoryService].memory
    val e: J2ExecutePort        = host[J2ExecuteService].execute
    val pc: J2ArchitecturalPort = host[J2ArchitecturalService].architectural
    val t: J2TrapPort           = host[J2TrapService].trap
    a.memoryRequest.address := e.memoryAddress
    a.memoryRequest.data    := e.memoryWriteData
    a.memoryRequest.write   := a.graph.state.ex.memoryWrite
    a.memoryRequest.size    := a.graph.state.ex.memorySize
// TAS continuation may run while its prefetch is deferred, but the next
    // instruction must wait for that fetch to finish.
    val reset: J2ResetPort = host[J2ResetService].reset
    // Finish a locked RMW, then stop issuing. Existing I/D responses still drain.
    reset.ready := reset.request && !m.active && !f.active && !m.locked
    val mayAdvance: Bool = !reset.request || m.locked
    a.advance := a.ready && d.ready && !mul.blocked && !(f.active && d.startInstruction) && mayAdvance
    a.control           := d.control
    a.metadata          := pc.metadata
    a.nextIdStall       := d.nextIdStall || host[j2.core.udi.J2DebugService].debug.hold
    a.cancelExWriteback := m.fault
    when(
      !m.active && (!f.active || m.locked) && (!t.sleeping || host[
        j2.core.udi.J2DebugService
      ].debug.wake) && !t.halted
    ) {
      a.ready := True
    } otherwise { a.ready := False }
    // Stop on the issue edge; waiting for registered busy would move one extra slot.
    when(m.issued || f.issued || (a.advance && t.enterSleep))(a.ready := False)
    when(t.halted)(a.ready                                            := False)
    builderLock.release()
  }
}
