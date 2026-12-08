package j2.board.wukong_v1

import spinal.core._
import j2.vendor.xilinx.XilinxIoBuf
import spinal.lib._
import scala.language.postfixOps

object J2Wukong {
  val ddrBase: BigInt  = 0x80000000L
  val ddrBytes: BigInt = 256 << 20
}

/** Wukong SoC with a serialized AHB5/CDC bridge to the native MIG interface. */
final class J2Wukong(
    clockHz: Int,
    socFactory: () => J2WukongSocBase,
    definitionName: String = "j2_wukong_v1"
) extends Component {
  setDefinitionName(definitionName)
  val io: Io = new Io
  class Io extends Bundle {
    val clk50: Bool        = in Bool ()
    val reset_n: Bool      = in Bool ()
    val uart_rx: Bool      = in Bool ()
    val uart_tx: Bool      = out Bool ()
    val led_n: Bits        = out Bits (2 bits)
    val gpio: Bits         = inout(Analog(Bits(24 bits)))
    val flash_cs_n: Bool   = out Bool ()
    val flash_clk: Bool    = out Bool ()
    val flash_dq: Bits     = inout(Analog(Bits(4 bits)))
    val ddr3_addr: Bits    = out Bits (14 bits)
    val ddr3_ba: Bits      = out Bits (3 bits)
    val ddr3_cas_n: Bool   = out Bool ()
    val ddr3_ras_n: Bool   = out Bool ()
    val ddr3_reset_n: Bool = out Bool ()
    val ddr3_we_n: Bool    = out Bool ()
    val ddr3_ck_n: Bits    = out Bits (1 bits)
    val ddr3_ck_p: Bits    = out Bits (1 bits)
    val ddr3_cke: Bits     = out Bits (1 bits)
    val ddr3_odt: Bits     = out Bits (1 bits)
    val ddr3_dm: Bits      = out Bits (2 bits)
    val ddr3_dq: Bits      = inout(Analog(Bits(16 bits)))
    val ddr3_dqs_n: Bits   = inout(Analog(Bits(2 bits)))
    val ddr3_dqs_p: Bits   = inout(Analog(Bits(2 bits)))
  }
  noIoPrefix()
  val pll: WukongSocMmcm         = new WukongSocMmcm(clockHz)
  val clockBuffer: XilinxBufg    = new XilinxBufg
  val feedbackBuffer: XilinxBufg = new XilinxBufg
  pll.CLKIN1       := io.clk50
  pll.RST          := !io.reset_n
  pll.PWRDWN       := False
  feedbackBuffer.I := pll.CLKFBOUT
  pll.CLKFBIN      := feedbackBuffer.O
  clockBuffer.I    := pll.CLKOUT0

  val ddrClocks: WukongDdrMmcm = new WukongDdrMmcm
  val ddrFeedback: XilinxBufg  = new XilinxBufg
  val ddrSystem: XilinxBufg    = new XilinxBufg
  val ddrReference: XilinxBufg = new XilinxBufg
  ddrClocks.CLKIN1  := io.clk50
  ddrClocks.RST     := !io.reset_n
  ddrClocks.PWRDWN  := False
  ddrFeedback.I     := ddrClocks.CLKFBOUT
  ddrClocks.CLKFBIN := ddrFeedback.O
  ddrSystem.I       := ddrClocks.CLKOUT0
  ddrReference.I    := ddrClocks.CLKOUT1
  val mig: WukongMig = new WukongMig
  mig.sys_clk_i := ddrSystem.O; mig.clk_ref_i := ddrReference.O
  // KEY0 resets MIG and both clock generators. Clock loss also resets MIG;
  // calibration readiness must never feed back into MIG's own reset.
  mig.sys_rst     := io.reset_n && pll.LOCKED && ddrClocks.LOCKED
  mig.app_sr_req  := False; mig.app_ref_req         := False; mig.app_zq_req    := False
  io.ddr3_addr    := mig.ddr3_addr; io.ddr3_ba      := mig.ddr3_ba
  io.ddr3_cas_n   := mig.ddr3_cas_n; io.ddr3_ras_n  := mig.ddr3_ras_n
  io.ddr3_reset_n := mig.ddr3_reset_n; io.ddr3_we_n := mig.ddr3_we_n
  io.ddr3_ck_n    := mig.ddr3_ck_n; io.ddr3_ck_p    := mig.ddr3_ck_p
  io.ddr3_cke     := mig.ddr3_cke; io.ddr3_odt      := mig.ddr3_odt; io.ddr3_dm := mig.ddr3_dm
  io.ddr3_dq <> mig.ddr3_dq; io.ddr3_dqs_n <> mig.ddr3_dqs_n; io.ddr3_dqs_p <> mig.ddr3_dqs_p
  val resetController: XilinxSystemReset = new XilinxSystemReset
  resetController.slowest_sync_clk := clockBuffer.O
  resetController.ext_reset_in     := !io.reset_n
  resetController.mb_debug_sys_rst := False
  // Calibration belongs to the UI clock domain. Assert immediately on loss,
  // but release the auxiliary reset request only after two SoC clock edges.
  // Register readiness in its source domain so the asynchronous reset input
  // cannot glitch when calibration and UI reset change at the same edge.
  val uiReadiness: UiReadiness = new UiReadiness
  class UiReadiness extends ClockingArea(ClockDomain(mig.ui_clk, mig.ui_clk_sync_rst)) {
    val ready: Bool = RegNext(mig.init_calib_complete) init False
  }
  val ddrNotReady: Bool = !uiReadiness.ready
  val ddrReadyReset: Bool = ResetCtrl
    .asyncAssertSyncDeassert(
      ddrNotReady,
      ClockDomain(clockBuffer.O)
    )
    .setName("ddrReadyReset")
  resetController.aux_reset_in := ddrReadyReset
  resetController.dcm_locked   := pll.LOCKED && ddrClocks.LOCKED
  val domain: ClockDomain = ClockDomain(
    clockBuffer.O,
    resetController.peripheral_reset(0),
    frequency = FixedFrequency(clockHz Hz)
  )
  val soc: J2WukongSocBase = domain(socFactory())
  soc.io.uartRx := io.uart_rx
  io.uart_tx    := soc.io.uartTx
  val uiClock: ClockDomain     = ClockDomain(mig.ui_clk, frequency = FixedFrequency(83333333 Hz))
  val bridgeResetRequest: Bool = Bool()
  bridgeResetRequest := domain.isResetActive
  val bridgeReset: Bool =
    ResetCtrl.asyncAssertSyncDeassert(bridgeResetRequest, uiClock).setName("bridgeReset")
  val bridge: J2AhbDdrBridge = new J2AhbDdrBridge(
    domain,
    uiClock.copy(reset = bridgeReset),
    J2Wukong.ddrBase,
    J2Wukong.ddrBytes
  )
  bridge.io.bus <> soc.io.memory
  bridge.io.calibrated := mig.init_calib_complete && !mig.ui_clk_sync_rst
  mig.app_addr         := bridge.io.native.address; mig.app_cmd     := bridge.io.native.command
  mig.app_en           := bridge.io.native.enable; mig.app_wdf_wren := bridge.io.native.writeEnable
  mig.app_wdf_end  := bridge.io.native.writeEnd; mig.app_wdf_data := bridge.io.native.writeData
  mig.app_wdf_mask := bridge.io.native.writeMask
  bridge.io.native.ready    := mig.app_rdy; bridge.io.native.writeReady    := mig.app_wdf_rdy
  bridge.io.native.readData := mig.app_rd_data; bridge.io.native.readValid := mig.app_rd_data_valid
  bridge.io.native.readEnd  := mig.app_rd_data_end

  for (bit <- 0 until 24) {
    val pad = new XilinxIoBuf
    XilinxIoBuf.connect(pad, soc.io.gpio, bit, io.gpio(bit))
  }
  io.flash_clk  := soc.io.spiClk
  io.flash_cs_n := soc.io.spiCs
  for (bit <- 0 until 4) {
    val pad = new XilinxIoBuf
    XilinxIoBuf.connect(pad, soc.io.spiData, bit, io.flash_dq(bit))
  }
  // Keep the unused active-low board LEDs off.
  io.led_n := B"11"
}
