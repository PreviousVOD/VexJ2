package j2.bus

import spinal.core._
import spinal.lib._
import j2.bus.ahb5.Ahb5
import j2.bus.apb.Apb4

final class J2ReadCache(val config: J2ReadCacheConfig = J2ReadCacheConfig()) extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val bus: Ahb5           = slave(J2Ahb.subordinate())
    val control: Apb4       = slave(J2Apb())
    val refill: J2ReadBurst = master(J2ReadBurst(log2Up(config.lineBytes / 4)))
    val invalidate: Bool    = in Bool ()
    val hold: Bool          = in Bool ()
    val busy: Bool          = out Bool ()
  }
  private val cache    = new J2ReadCacheEngine(config)
  private val endpoint = new J2AhbMemoryEndpoint
  endpoint.io.ahb <> io.bus
  cache.io.bus <> endpoint.io.memory
  val validAddress: Bool = io.control.PADDR === 0
  io.control.PREADY    := True
  io.control.PRDATA    := 0
  io.control.PRDATA(1) := cache.io.busy
  io.control.PSLVERR   := io.control.PSEL(0) && io.control.PENABLE && !validAddress
  val softwareInvalidate: Bool = io.control.PSEL(0) && io.control.PENABLE && validAddress &&
    io.control.PWRITE && io.control.PSTRB(0) && io.control.PWDATA(0)
  io.refill <> cache.io.refill
  cache.io.invalidate := io.invalidate || softwareInvalidate
  cache.io.hold       := io.hold
  io.busy             := cache.io.busy
}
