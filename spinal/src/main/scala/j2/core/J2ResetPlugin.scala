package j2.core

import spinal.core._
import spinal.lib._
import spinal.lib.misc.plugin.FiberPlugin

/** System-domain reset sequencer, shared by every CPU configuration. */
final class J2ResetPlugin extends FiberPlugin with J2ResetService {
  val allocation = during build new Area {
    val port = new J2ResetPort
  }
  override def reset: J2ResetPort = allocation.get.port

  val logic = during build new Area {
    val external = host[J2ExternalService]
    // These registers must survive local CPU reset. All pipeline plugins use coreClock.
    val controller = new ClockingArea(external.systemClock) {
      // All cores start held; the SoC's request level decides which ones are released.
      val held     = RegInit(True)
      val draining = RegInit(False)
      val request =
        external.external.resetRequest || host[j2.core.udi.J2DebugService].debug.resetHold
      val port = allocation.get.port
      port.request := request || draining
      port.vector  := external.external.resetVector
      external.coreReset := ResetCtrl.asyncAssertSyncDeassert(
        external.systemClock.isResetActive || held,
        external.systemClock,
        HIGH,
        HIGH
      )
      when(held) {
        when(!request)(held := False)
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
