package j2

import j2.board.wukong_v1.J2Wukong
import j2.board.wukong_v1_quad.J2WukongQuadSoc
import j2.vendor.xilinx.XilinxMemoryBackend

object Generate_WukongQuad extends App {
  require(args.isEmpty, "Generate_WukongQuad takes no arguments")
  private val socConfig = J2WukongQuadSoc.config.copy(romHex =
    sys.env.getOrElse("J2_ROM_HEX", "../build/wukong-v1-quad/rom/boot.hex")
  )
  private val output = sys.env.getOrElse("J2_SPINAL_OUT", "../build/wukong-v1-quad/rtl")
  private val config = XilinxMemoryBackend.configure(Generate.config(output))
  config.generateVerilog(
    new J2Wukong(
      socConfig,
      c => new J2WukongQuadSoc(c),
      "j2_wukong_v1_quad"
    )
  )
}
