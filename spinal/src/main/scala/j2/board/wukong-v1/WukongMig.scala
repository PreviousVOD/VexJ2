package j2.board.wukong_v1

import spinal.core._
import scala.language.postfixOps

/** MIG 4.2 generated from fpga/wukong-v1/mig.prj. */
final class WukongMig extends BlackBox {
  setDefinitionName("wukong_mig")
  val sys_clk_i: Bool           = in Bool ()
  val clk_ref_i: Bool           = in Bool ()
  val sys_rst: Bool             = in Bool ()
  val ui_clk: Bool              = out Bool ()
  val ui_clk_sync_rst: Bool     = out Bool ()
  val init_calib_complete: Bool = out Bool ()
  val app_addr: UInt            = in UInt (28 bits)
  val app_cmd: Bits             = in Bits (3 bits)
  val app_en: Bool              = in Bool ()
  val app_wdf_end: Bool         = in Bool ()
  val app_wdf_wren: Bool        = in Bool ()
  val app_wdf_data: Bits        = in Bits (128 bits)
  val app_wdf_mask: Bits        = in Bits (16 bits)
  val app_rdy: Bool             = out Bool ()
  val app_wdf_rdy: Bool         = out Bool ()
  val app_rd_data_end: Bool     = out Bool ()
  val app_rd_data_valid: Bool   = out Bool ()
  val app_rd_data: Bits         = out Bits (128 bits)
  val app_sr_req: Bool          = in Bool ()
  val app_ref_req: Bool         = in Bool ()
  val app_zq_req: Bool          = in Bool ()
  val ddr3_addr: Bits           = out Bits (14 bits)
  val ddr3_ba: Bits             = out Bits (3 bits)
  val ddr3_cas_n: Bool          = out Bool ()
  val ddr3_ras_n: Bool          = out Bool ()
  val ddr3_reset_n: Bool        = out Bool ()
  val ddr3_we_n: Bool           = out Bool ()
  val ddr3_ck_n: Bits           = out Bits (1 bits)
  val ddr3_ck_p: Bits           = out Bits (1 bits)
  val ddr3_cke: Bits            = out Bits (1 bits)
  val ddr3_odt: Bits            = out Bits (1 bits)
  val ddr3_dm: Bits             = out Bits (2 bits)
  val ddr3_dq: Bits             = inout(Analog(Bits(16 bits)))
  val ddr3_dqs_n: Bits          = inout(Analog(Bits(2 bits)))
  val ddr3_dqs_p: Bits          = inout(Analog(Bits(2 bits)))
}
