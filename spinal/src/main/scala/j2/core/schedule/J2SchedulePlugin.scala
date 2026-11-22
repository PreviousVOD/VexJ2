package j2.core.schedule

import j2.core._
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin
import spinal.core.fiber.Retainer

/** The builder is the only consumer of this construction-time service. */
trait J2PipelineService { def buildPipeline(): Unit }

final class J2PipelineBuilderPlugin extends FiberPlugin {
  val elaborationLock = Retainer()
  val logic = during build new Area {
    elaborationLock.await()
    host[J2PipelineService].buildPipeline()
  }
}

final class J2SchedulePlugin(resetControl: Boolean = false)
    extends FiberPlugin
    with J2ScheduleService
    with J2PipelineService {
  val allocation = during build new Area {
    val port                           = new J2SchedulePort
    val ready                          = RegInit(False)
    val advance                        = Bool()
    val control                        = new J2MicrocodeControl
    val metadata                       = new J2InstructionMetadata
    val memoryRequest                  = new J2MemoryRequest
    val nextIdStall, cancelExWriteback = Bool()
    val graph = new J2PipelineLogic(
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

  val logic = during setup new Area {
    val builderLock = host[J2PipelineBuilderPlugin].elaborationLock()
    awaitBuild()
    val a   = allocation.get
    val d   = host[J2DecodeService].decode
    val f   = host[J2FetchService].fetch
    val mul = host[J2MultiplyService].multiply
    val m   = host[J2MemoryService].memory
    val e   = host[J2ExecuteService].execute
    val pc  = host[J2ArchitecturalService].architectural
    val t   = host[J2TrapService].trap
    a.memoryRequest.address := e.memoryAddress
    a.memoryRequest.data    := e.memoryWriteData
    a.memoryRequest.write   := a.graph.state.ex.memoryWrite
    a.memoryRequest.size    := a.graph.state.ex.memorySize
// TAS continuation may run while its prefetch is deferred, but the next
    // instruction must wait for that fetch to finish.
    val mayAdvance = if (resetControl) {
      val external = host[J2ExternalService].external
      // Finish a locked RMW, then stop issuing. Existing I/D responses still drain.
      external.resetReady := external.resetRequest && !m.active && !f.active && !m.locked
      !external.resetRequest || m.locked
    } else True
    a.advance := a.ready && d.ready && !mul.blocked && !(f.active && d.startInstruction) && mayAdvance
    a.control           := d.control
    a.metadata          := pc.metadata
    a.nextIdStall       := d.nextIdStall
    a.cancelExWriteback := m.fault
    when(!m.active && (!f.active || m.locked) && !t.sleeping && !t.halted) {
      a.ready := True
    } otherwise { a.ready := False }
    // Stop on the issue edge; waiting for registered busy would move one extra slot.
    when(m.issued || f.issued || (a.advance && t.enterSleep))(a.ready := False)
    when(t.halted)(a.ready                                            := False)
    builderLock.release()
  }
}
