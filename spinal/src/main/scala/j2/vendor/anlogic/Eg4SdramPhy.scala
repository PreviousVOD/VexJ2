package j2.vendor.anlogic

import spinal.core._
import scala.language.postfixOps

final class Eg4SdramPhy extends BlackBox {
  val clk: Bool   = in Bool ()
  val ras_n: Bool = in Bool ()
  val cas_n: Bool = in Bool ()
  val we_n: Bool  = in Bool ()
  val addr: Bits  = in Bits (11 bits)
  val ba: Bits    = in Bits (2 bits)
  val dq: Bits    = inout(Analog(Bits(32 bits)))
  val cs_n: Bool  = in Bool ()
  val dm0: Bool   = in Bool ()
  val dm1: Bool   = in Bool ()
  val dm2: Bool   = in Bool ()
  val dm3: Bool   = in Bool ()
  val cke: Bool   = in Bool ()
  setDefinitionName("EG_PHY_SDRAM_2M_32")
}
