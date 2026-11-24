package j2.board.wukong_v1

import spinal.core._

final class XilinxBufg extends BlackBox {
  val I: Bool = in Bool ()
  val O: Bool = out Bool ()
  setDefinitionName("BUFG")
}

/** 50 MHz input, 800/900 MHz VCO, fractional divide by 12.5: exactly 64/72 MHz. */
final class WukongSocMmcm(clockHz: Int = 72000000) extends BlackBox {
  require(clockHz == 64000000 || clockHz == 72000000)
  val CLKIN1: Bool   = in Bool ()
  val CLKFBIN: Bool  = in Bool ()
  val PWRDWN: Bool   = in Bool ()
  val RST: Bool      = in Bool ()
  val CLKOUT0: Bool  = out Bool ()
  val CLKFBOUT: Bool = out Bool ()
  val LOCKED: Bool   = out Bool ()
  setDefinitionName("MMCME2_BASE")
  addGeneric("CLKIN1_PERIOD", 20.0)
  addGeneric("DIVCLK_DIVIDE", 1)
  addGeneric(
    "CLKFBOUT_MULT_F",
    if (clockHz == 64000000) { 16.0 }
    else { 18.0 }
  )
  addGeneric("CLKOUT0_DIVIDE_F", 12.5)
  addGeneric("STARTUP_WAIT", "FALSE")
}

/** 50 MHz input, 1 GHz VCO: 166.667 MHz MIG input and 200 MHz IDELAY reference. */
final class WukongDdrMmcm extends BlackBox {
  val CLKIN1: Bool   = in Bool ()
  val CLKFBIN: Bool  = in Bool ()
  val PWRDWN: Bool   = in Bool ()
  val RST: Bool      = in Bool ()
  val CLKOUT0: Bool  = out Bool ()
  val CLKOUT1: Bool  = out Bool ()
  val CLKFBOUT: Bool = out Bool ()
  val LOCKED: Bool   = out Bool ()
  setDefinitionName("MMCME2_BASE")
  addGeneric("CLKIN1_PERIOD", 20.0)
  addGeneric("DIVCLK_DIVIDE", 1)
  addGeneric("CLKFBOUT_MULT_F", 20.0)
  addGeneric("CLKOUT0_DIVIDE_F", 6.0)
  addGeneric("CLKOUT1_DIVIDE", 5)
  addGeneric("STARTUP_WAIT", "FALSE")
}
