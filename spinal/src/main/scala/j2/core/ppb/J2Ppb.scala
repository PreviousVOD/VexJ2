package j2.core.ppb

import j2.bus.{J2AddressMap, J2Ahb}
import j2.bus.ahb5._
import j2.bus.apb._
import j2.bus.J2Apb
import spinal.core._
import spinal.lib._
import spinal.lib.bus.misc.SizeMapping
import scala.language.postfixOps

object J2Ppb {
  val aperture: SizeMapping   = J2AddressMap.ppb
  val systemInfo: SizeMapping = SizeMapping(aperture.base, 0x100)
  val intc: SizeMapping       = SizeMapping(aperture.base + 0x900, 0x200)
  val udi: SizeMapping        = SizeMapping(aperture.base + 0x100, 0x100)
  val aseUbc: SizeMapping     = SizeMapping(aperture.base + 0x200, 0x100)
  val userUbc: SizeMapping    = SizeMapping(aperture.base + 0x300, 0x100)
  val aseMemory: SizeMapping  = SizeMapping(aperture.base + 0x10000, 0x1000)
}

/** Split the private aperture from an external manager port. Address selection and response
  * ownership are separate: a following address must not redirect an outstanding response.
  */
final class J2PpbRouter extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val input: Ahb5Master    = slave(J2Ahb.manager())
    val external: Ahb5Master = master(J2Ahb.manager())
    val privateBus: Ahb5     = master(J2Ahb.subordinate())
  }
  private val privateAddress         = J2Ppb.aperture.hit(io.input.address.HADDR)
  private val privateData            = RegInit(False)
  private val privateReady           = io.privateBus.HREADYOUT
  private val externalAddressAllowed = !privateAddress && (!privateData || privateReady)

  // Complete a private response and hand off the next external address on the same
  // edge only when the independent external manager port can accept that address.
  io.input.HREADY := Mux(
    privateData,
    privateReady && (privateAddress || io.external.HREADY),
    io.external.HREADY
  )
  io.input.HRESP  := Mux(privateData, io.privateBus.HRESP, io.external.HRESP)
  io.input.HRDATA := Mux(privateData, io.privateBus.HRDATA, io.external.HRDATA)
  when(io.input.HREADY)(privateData := privateAddress)

  io.privateBus.address := io.input.address
  io.privateBus.HWDATA  := io.input.HWDATA
  io.privateBus.HSEL    := privateAddress
  io.privateBus.HREADY  := io.input.HREADY

  io.external.address := io.input.address
  // This also suppresses IDLE reservations: the shared fabric observes HMASTLOCK even
  // without a transfer. A private TAS must never reserve a shared subordinate.
  when(!externalAddressAllowed) {
    io.external.address.HTRANS    := Ahb5Trans.IDLE
    io.external.address.HMASTLOCK := False
  }
  io.external.HWDATA := io.input.HWDATA
}

/** Check the original access width before the BE32 bridge aligns the APB word address. */
final class J2PpbBridge extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val bus: Ahb5 = slave(J2Ahb.subordinate())
    val apb: Apb4 = master(Apb4(Apb4Config(32, 32)))
  }
  private val bridge = new Ahb5ToApb4Bridge(J2Ahb.config, wordInvariantBigEndian = true)
  private val error  = new Ahb5DefaultSubordinate(J2Ahb.config)
  private val bus    = io.bus
  private val addr   = bus.address.HADDR
  private val userBbrHalfword = bus.address.HSIZE === 1 &&
    (addr === J2Ppb.userUbc.base + 0xa0 || addr === J2Ppb.userUbc.base + 0xb0)
  // The bridge checks natural alignment and the maximum transfer size for RAM.
  private val legal = J2Ppb.aseMemory.hit(addr) || userBbrHalfword ||
    (bus.address.HSIZE === 2 && addr(1 downto 0) === 0)
  private val dataLegal = RegInit(False)
  when(bus.HREADY)(dataLegal := bus.HSEL && legal)
  for ((target, selected) <- Seq(bridge.io.ahb -> legal, error.io.bus -> !legal)) {
    target.address := bus.address
    target.HWDATA  := bus.HWDATA
    target.HREADY  := bus.HREADY
    target.HSEL    := bus.HSEL && selected
  }
  bus.HREADYOUT := Mux(dataLegal, bridge.io.ahb.HREADYOUT, error.io.bus.HREADYOUT)
  bus.HRESP     := Mux(dataLegal, bridge.io.ahb.HRESP, error.io.bus.HRESP)
  bus.HRDATA    := Mux(dataLegal, bridge.io.ahb.HRDATA, error.io.bus.HRDATA)
  io.apb <> bridge.io.apb
}

/** Serialize two local APB ports. A waiting initiator can already be in ACCESS when selected, so
  * generate a fresh SETUP and hold its grant through every wait state.
  */
final class J2PpbAccessMux(config: Apb4Config) extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val primary: Apb4        = slave(Apb4(config))
    val secondary: Apb4      = slave(Apb4(config))
    val reservePrimary: Bool = in Bool ()
    val output: Apb4         = master(Apb4(config))
  }
  private val access       = RegInit(False)
  private val primaryOwner = RegInit(False)
  private val primary      = Mux(access, primaryOwner, io.primary.PSEL(0))
  private val selected     = Mux(primary, io.primary, io.secondary)
  private val enable       = selected.PSEL(0) && (access || primary || !io.reservePrimary)
  io.output.PSEL(0) := enable
  io.output.PENABLE := access
  io.output.PADDR   := selected.PADDR
  io.output.PWRITE  := selected.PWRITE
  io.output.PWDATA  := selected.PWDATA
  io.output.PSTRB   := selected.PSTRB
  io.output.PPROT   := selected.PPROT
  for ((port, granted) <- Seq(io.primary -> primary, io.secondary -> !primary)) {
    port.PREADY  := granted && access && io.output.PREADY
    port.PRDATA  := io.output.PRDATA
    port.PSLVERR := port.PREADY && io.output.PSLVERR
  }
  when(!access && enable) {
    primaryOwner := primary
    access       := True
  }
  when(io.output.fire)(access := False)
}

/** All CPU-visible private leaves share one APB4 address decoder. */
final class J2PpbFabric(coreId: Int = 0, coreCount: Int = 1, udiEnabled: Boolean = false)
    extends Component {
  private val config = Apb4Config(32, 32)
  val io: Io         = new Io
  class Io extends Bundle {
    val bus: Apb4       = slave(Apb4(config))
    val udi: Apb4       = if (udiEnabled) master(Apb4(config)) else null
    val aseDebug: Apb4  = if (udiEnabled) slave(J2Apb()) else null
    val aseLocked: Bool = if (udiEnabled) in Bool () else null
    val intc: Apb4      = master(Apb4(config))
    val aseUbc: Apb4    = master(Apb4(config))
    val userUbc: Apb4   = master(Apb4(config))
  }
  private val mappings = Seq(
    J2Ppb.intc,
    J2Ppb.systemInfo,
    J2Ppb.aseUbc,
    J2Ppb.userUbc,
    J2Ppb.aseMemory
  ) ++ (if (udiEnabled) Seq(J2Ppb.udi) else Nil)
  private val matrix = new Apb4Matrix(config, mappings)
  matrix.io.input <> io.bus
  io.intc <> matrix.io.outputs(0)
  private val info = new J2SystemInfo(coreId, coreCount)
  J2Apb.connect(matrix.io.outputs(1), info.io.bus)
  io.aseUbc <> matrix.io.outputs(2)
  io.userUbc <> matrix.io.outputs(3)
  private val ram = new J2AseRam
  if (udiEnabled) {
    io.udi <> matrix.io.outputs(5)
    val ramPorts = new J2PpbAccessMux(J2Apb.config)
    J2Apb.connect(matrix.io.outputs(4), ramPorts.io.primary)
    ramPorts.io.secondary <> io.aseDebug
    ramPorts.io.reservePrimary := io.aseLocked
    ram.io.bus <> ramPorts.io.output
  } else {
    J2Apb.connect(matrix.io.outputs(4), ram.io.bus)
  }
}

/** One synchronous read in SETUP, one byte-masked write on ACCESS completion. */
final class J2AseRam extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val bus: Apb4 = slave(J2Apb())
  }
  private val words   = J2Ppb.aseMemory.size.toInt / 4
  private val bus     = io.bus
  private val address = bus.PADDR(bus.config.addressWidth - 1 downto 2)
  private val banks   = Seq.fill(4)(Mem(Bits(8 bits), words))
  for ((bank, lane) <- banks.zipWithIndex) {
    bank.setTechnology(ramBlock)
    bank.initBigInt(Seq.fill(words)(BigInt(0)))
    bus.PRDATA(lane * 8, 8 bits) := bank.readSync(
      address,
      bus.PSEL(0) && !bus.PENABLE && !bus.PWRITE
    )
    bank.write(address, bus.PWDATA(lane * 8, 8 bits), bus.fire && bus.PWRITE && bus.PSTRB(lane))
  }
  bus.PREADY  := True
  bus.PSLVERR := False
}
