package j2.board.atk_s6_pro

import spinal.core._

private object AtkSocDcm {
  val referenceHz: Int = 25000000

  /** Pick the smallest legal divider that produces the requested frequency rounded to 1 Hz. */
  def ratio(hz: Int): (Int, Int) = {
    require(hz >= 5000000 && hz <= 333000000, "Spartan-6 -2 CLKFX range is 5–333 MHz")
    val ratios = for (d <- 1 to 256) yield (math.round(hz.toDouble * d / referenceHz).toInt, d)
    ratios.find { case (m, d) =>
      m >= 2 && m <= 256 && math.round(referenceHz.toDouble * m / d) == hz
    }.getOrElse(throw new IllegalArgumentException(s"Cannot generate ${hz} Hz from the 25 MHz MIG clock"))
  }
}

private final class AtkSocDcm(hz: Int) extends BlackBox {
  setDefinitionName("DCM_CLKGEN")
  private val ratio = AtkSocDcm.ratio(hz)
  addGeneric("CLKIN_PERIOD", 40.0)
  addGeneric("CLKFX_MULTIPLY", ratio._1)
  addGeneric("CLKFX_DIVIDE", ratio._2)
  val CLKIN: Bool     = in Bool ()
  val RST: Bool       = in Bool ()
  val FREEZEDCM: Bool = in Bool ()
  val PROGCLK: Bool   = in Bool ()
  val PROGDATA: Bool  = in Bool ()
  val PROGEN: Bool    = in Bool ()
  val CLKFX: Bool     = out Bool ()
  val LOCKED: Bool    = out Bool ()
}

private final class AtkClockBuffer extends BlackBox {
  setDefinitionName("BUFG")
  val I: Bool = in Bool ()
  val O: Bool = out Bool ()
}
