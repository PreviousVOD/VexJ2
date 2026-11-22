package j2.core.ppb

import j2.bus.{J2AddressMap, J2Ahb}
import j2.bus.ahb5._
import j2.bus.apb._
import j2.periph.J2Sram
import spinal.core._
import spinal.lib._
import spinal.lib.bus.misc.SizeMapping

object J2Ppb {
  val aperture   = J2AddressMap.ppb
  val registers  = SizeMapping(aperture.base, 0x1000)
  val systemInfo = SizeMapping(aperture.base, 0x100)
  val intc       = SizeMapping(aperture.base + 0x900, 0x200)
  val aseUbc     = SizeMapping(aperture.base + 0x200, 0x100)
  val userUbc    = SizeMapping(aperture.base + 0x300, 0x100)
  val aseMemory  = SizeMapping(aperture.base + 0x10000, 0x1000)
}

/** Split the private aperture from an external manager port. Address selection and response
  * ownership are separate: a following address must not redirect an outstanding response.
  */
final class J2PpbRouter extends Component {
  val io = new Bundle {
    val input      = slave(J2Ahb.manager())
    val external   = master(J2Ahb.manager())
    val privateBus = master(J2Ahb.subordinate())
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

/** Private executable SRAM plus register width/alignment checks and an AHB/APB bridge. The INTC
  * port uses absolute addresses; system information is a private read-only leaf.
  */
final class J2PpbFabric(coreId: Int = 0, coreCount: Int = 1) extends Component {
  val io = new Bundle {
    val bus             = slave(J2Ahb.subordinate())
    val intc            = master(Apb4(Apb4Config(32, 32)))
    val aseUbc, userUbc = master(Apb4(Apb4Config(32, 32)))
  }
  private val decoder =
    new Ahb5SubordinateDecoder(J2Ahb.config, Seq(J2Ppb.registers, J2Ppb.aseMemory))
  decoder.io.input <> io.bus
  private val ram = new J2Sram(J2Ppb.aseMemory.size.toInt, J2Ppb.aseMemory.base)
  ram.io.bus <> decoder.io.outputs(1)
  private val registers = decoder.io.outputs(0)
  private val bridge    = new Ahb5ToApb4Bridge(J2Ahb.config, wordInvariantBigEndian = true)
  private val error     = new Ahb5DefaultSubordinate(J2Ahb.config)
  private val userBbrHalfword = registers.address.HSIZE === 1 &&
    (registers.address.HADDR === J2Ppb.userUbc.base + 0xa0 ||
      registers.address.HADDR === J2Ppb.userUbc.base + 0xb0)
  private val legal = (registers.address.HSIZE === 2 &&
    registers.address.HADDR(1 downto 0) === 0) || userBbrHalfword
  private val dataLegal = RegInit(False)
  when(registers.HREADY)(dataLegal := registers.HSEL && legal)
  for ((target, selected) <- Seq(bridge.io.ahb -> legal, error.io.bus -> !legal)) {
    target.address := registers.address
    target.HWDATA  := registers.HWDATA
    target.HREADY  := registers.HREADY
    target.HSEL    := registers.HSEL && selected
  }
  registers.HREADYOUT := Mux(dataLegal, bridge.io.ahb.HREADYOUT, error.io.bus.HREADYOUT)
  registers.HRESP     := Mux(dataLegal, bridge.io.ahb.HRESP, error.io.bus.HRESP)
  registers.HRDATA    := Mux(dataLegal, bridge.io.ahb.HRDATA, error.io.bus.HRDATA)

  private val matrix =
    new Apb4Matrix(bridge.apbConfig, Seq(J2Ppb.intc, J2Ppb.systemInfo, J2Ppb.aseUbc, J2Ppb.userUbc))
  matrix.io.input <> bridge.io.apb
  io.intc <> matrix.io.outputs(0)
  io.aseUbc <> matrix.io.outputs(2)
  io.userUbc <> matrix.io.outputs(3)
  private val info = new J2SystemInfo(coreId, coreCount)
  j2.bus.J2Apb.connect(matrix.io.outputs(1), info.io.bus)
}
