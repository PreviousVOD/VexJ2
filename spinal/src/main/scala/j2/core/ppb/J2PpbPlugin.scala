package j2.core.ppb

import j2.bus.{J2Ahb, J2Apb, J2Biu}
import j2.core._
import j2.core.ubc.J2UbcService
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin
import j2.bus.ahb5.Ahb5Master
import j2.bus.apb.Apb4
import spinal.core.fiber.Handle
import scala.language.postfixOps

/** Owns both core-side bus ports; the memory/fetch plugins do not decode PPB addresses. */
final class J2PpbPlugin(coreId: Int = 0, coreCount: Int = 1, udiEnabled: Boolean = false)
    extends FiberPlugin
    with J2CoreBusService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val instruction: Ahb5Master = J2Ahb.manager()
    val data: Ahb5Master        = J2Ahb.manager()
  }
  override def instructionBus: Ahb5Master = allocation.get.instruction
  override def dataBus: Ahb5Master        = allocation.get.data

  val logic: Handle[Logic] = during build new Logic
  class Logic extends Area {
    val external: J2CoreIo = host[J2ExternalService].external
    val data: J2PpbRouter  = new J2PpbRouter
    val fetch: J2PpbRouter = new J2PpbRouter
    val domain: ClockDomain =
      if (udiEnabled) host[J2ExternalService].systemClock else ClockDomain.current
    val fabric: J2PpbFabric = domain(new J2PpbFabric(coreId, coreCount, udiEnabled))
    val privateBiu: J2Biu   = new J2Biu(J2Ahb.config, 2)
    val bridge: J2PpbBridge = new J2PpbBridge
    data.io.input <> dataBus
    fetch.io.input <> instructionBus
    external.dbus <> data.io.external
    external.ibus <> fetch.io.external
    privateBiu.io.managers(0) <> fetch.io.privateBus
    privateBiu.io.managers(1) <> data.io.privateBus
    bridge.io.bus <> privateBiu.io.subordinate
    fabric.io.bus <> bridge.io.apb
    if (udiEnabled) {
      val udi = host[j2.core.udi.J2DebugService]
      fabric.io.aseDebug <> udi.aseMemory
      fabric.io.aseLocked := privateBiu.io.subordinate.address.HMASTLOCK
      J2Apb.connect(fabric.io.udi, udi.registers)
    }
    val ubc: J2UbcService = host[J2UbcService]
    J2Apb.connect(fabric.io.aseUbc, ubc.aseRegisters)
    J2Apb.connect(fabric.io.userUbc, ubc.userRegisters)

    val source: Apb4 = fabric.io.intc
    val target: Apb4 = host[J2InterruptService].registers
    // The base is not aligned to 512 bytes; truncate only after subtraction.
    target.PADDR   := (source.PADDR - U(J2Ppb.intc.base, 32 bits)).resized
    target.PSEL    := source.PSEL
    target.PENABLE := source.PENABLE
    target.PWRITE  := source.PWRITE
    target.PWDATA  := source.PWDATA
    target.PSTRB   := source.PSTRB
    target.PPROT   := source.PPROT
    source.PREADY  := target.PREADY
    source.PSLVERR := target.PSLVERR
    source.PRDATA  := target.PRDATA
  }
}
