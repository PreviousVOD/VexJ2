package j2.core

import spinal.core._
import spinal.lib._
import spinal.lib.misc.plugin.FiberPlugin
import spinal.core.fiber.Handle

/** System-domain reset sequencer, shared by every CPU configuration. */
final class J2ResetPlugin extends FiberPlugin with J2ResetService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val port: J2ResetPort = new J2ResetPort
  }
  override def reset: J2ResetPort = allocation.get.port

  val logic: Handle[Logic] = during build new Logic
  class Logic extends Area {
    val external: J2ExternalService = host[J2ExternalService]
    // These registers must survive local CPU reset. All pipeline plugins use coreClock.
    val controller: Controller = new Controller
    class Controller extends ClockingArea(external.systemClock) {
      // All cores start held; the SoC's request level decides which ones are released.
      val held: Bool     = RegInit(True)
      val draining: Bool = RegInit(False)
      val request: Bool =
        external.external.resetRequest || host[j2.core.udi.J2DebugService].debug.resetHold
      val port: J2ResetPort = allocation.get.port
      // The core stays in reset until this register has sampled the strap.
      val littleEndian: Bool = Reg(Bool())
      port.littleEndian := littleEndian
      port.request      := request || draining
      port.vector       := external.external.resetVector
      external.coreReset := ResetCtrl.asyncAssertSyncDeassert(
        external.systemClock.isResetActive || held,
        external.systemClock,
        HIGH,
        HIGH
      )
      when(held) {
        when(!request) {
          littleEndian := external.external.littleEndian
          held         := False
        }
      }.otherwise {
        when(request)(draining := True)
        when(port.ready) {
          held     := True
          draining := False
        }
      }
    }
  }
}
