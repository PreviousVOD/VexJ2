package j2.vendor.anlogic

import spinal.core._
import spinal.lib.io.TriStateArray
import scala.language.postfixOps

final class Eg4IoBuf extends BlackBox {
  val ipad: Bool   = in Bool ()
  val opad: Bool   = out Bool ()
  val bpad: Bool   = inout(Analog(Bool()))
  val rst: Bool    = in Bool ()
  val ce: Bool     = in Bool ()
  val isclk: Bool  = in Bool ()
  val ipclk: Bool  = in Bool ()
  val osclk: Bool  = in Bool ()
  val opclk: Bool  = in Bool ()
  val ts: Bool     = in Bool ()
  val doData: Bits = in Bits (4 bits)
  doData.setName("do")
  val di: Bool  = out Bool ()
  val diq: Bits = out Bits (4 bits)
  setDefinitionName("EG_PHY_PAD")
  addGeneric("MODE", "BI")
  addGeneric("TSMUX", "TS")
  addGeneric("IOTYPE", "LVCMOS33")
  addGeneric("DRIVE", "12")
}

object Eg4IoBuf {

  /** Connect a combinational bidirectional pad without adding RTL hierarchy. */
  def connect(pad: Eg4IoBuf, bus: TriStateArray, bit: Int, pin: Bool): Unit = {
    pad.ipad   := False
    pad.rst    := False
    pad.ce     := True
    pad.isclk  := False
    pad.ipclk  := False
    pad.osclk  := False
    pad.opclk  := False
    pad.ts     := !bus.writeEnable(bit)
    pad.doData := bus.write(bit).asBits.resize(4)
    pad.bpad <> pin
    bus.read(bit) := pad.di
  }
}
