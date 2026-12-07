package j2.board.atk_s6_pro

import j2.bus.{J2AhbMemoryEndpoint, J2MemoryPort}
import spinal.core._
import spinal.lib._
import scala.language.postfixOps

final class AtkDdrPins extends Bundle {
  val dram_dq: Bits      = inout(Analog(Bits(16 bits)))
  val dram_a: Bits       = out Bits (14 bits)
  val dram_ba: Bits      = out Bits (3 bits)
  val dram_ras_n: Bool   = out Bool ()
  val dram_cas_n: Bool   = out Bool ()
  val dram_we_n: Bool    = out Bool ()
  val dram_cke: Bool     = out Bool ()
  val dram_odt: Bool     = out Bool ()
  val dram_reset_n: Bool = out Bool ()
  val dram_dm: Bool      = out Bool ()
  val dram_udm: Bool     = out Bool ()
  val dram_dqs: Bool     = inout(Analog(Bool()))
  val dram_dqs_n: Bool   = inout(Analog(Bool()))
  val dram_udqs: Bool    = inout(Analog(Bool()))
  val dram_udqs_n: Bool  = inout(Analog(Bool()))
  val dram_ck: Bool      = out Bool ()
  val dram_ck_n: Bool    = out Bool ()
  val rzq: Bool          = inout(Analog(Bool()))
  val zio: Bool          = inout(Analog(Bool()))
}

/** MIG 3.92 native P0. Command addresses are byte offsets and BL is words minus one. */
final class AtkMcb extends BlackBox {
  setDefinitionName("ddr3")
  val mcb3: AtkDdrPins          = new AtkDdrPins
  val c3_sys_clk: Bool          = in Bool ()
  val c3_sys_rst_i: Bool        = in Bool ()
  val c3_clk0: Bool             = out Bool ()
  val c3_rst0: Bool             = out Bool ()
  val c3_calib_done: Bool       = out Bool ()
  val c3_p0_cmd_clk: Bool       = in Bool ()
  val c3_p0_cmd_en: Bool        = in Bool ()
  val c3_p0_cmd_instr: Bits     = in Bits (3 bits)
  val c3_p0_cmd_bl: UInt        = in UInt (6 bits)
  val c3_p0_cmd_byte_addr: UInt = in UInt (30 bits)
  val c3_p0_cmd_full: Bool      = out Bool ()
  val c3_p0_wr_clk: Bool        = in Bool ()
  val c3_p0_wr_en: Bool         = in Bool ()
  val c3_p0_wr_mask: Bits       = in Bits (4 bits)
  val c3_p0_wr_data: Bits       = in Bits (32 bits)
  val c3_p0_wr_full: Bool       = out Bool ()
  val c3_p0_wr_error: Bool      = out Bool ()
  val c3_p0_rd_clk: Bool        = in Bool ()
  val c3_p0_rd_en: Bool         = in Bool ()
  val c3_p0_rd_data: Bits       = out Bits (32 bits)
  val c3_p0_rd_empty: Bool      = out Bool ()
  val c3_p0_rd_error: Bool      = out Bool ()
}

final class AtkMcbPort(mcb: AtkMcb, calibrated: Bool) extends Area {
  val endpoint: J2AhbMemoryEndpoint = new J2AhbMemoryEndpoint
  private val port: J2MemoryPort = endpoint.io.memory
  private val pending = RegInit(False)
  private val read    = RegInit(False)
  port.cmd.ready := calibrated && !pending && !mcb.c3_p0_cmd_full &&
    (!port.cmd.write || !mcb.c3_p0_wr_full)
  when(port.cmd.fire) {
    pending := True
    read    := !port.cmd.write
  }
  when(port.rsp.fire)(pending := False)
  mcb.c3_p0_cmd_clk       := ClockDomain.current.readClockWire
  mcb.c3_p0_wr_clk        := ClockDomain.current.readClockWire
  mcb.c3_p0_rd_clk        := ClockDomain.current.readClockWire
  mcb.c3_p0_cmd_en        := port.cmd.fire
  mcb.c3_p0_cmd_instr     := Mux(port.cmd.write, B"000", B"001")
  mcb.c3_p0_cmd_bl        := 0
  mcb.c3_p0_cmd_byte_addr := (port.cmd.address(27 downto 2) @@ U(0, 2 bits)).resized
  mcb.c3_p0_wr_en         := port.cmd.fire && port.cmd.write
  mcb.c3_p0_wr_mask       := ~port.cmd.mask
  mcb.c3_p0_wr_data       := port.cmd.data
  port.rsp.valid          := pending && (!read || !mcb.c3_p0_rd_empty)
  port.rsp.data           := mcb.c3_p0_rd_data
  port.rsp.error          := mcb.c3_p0_rd_error || mcb.c3_p0_wr_error
  mcb.c3_p0_rd_en         := port.rsp.fire && read
}
