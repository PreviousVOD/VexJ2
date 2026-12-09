package j2

import j2.board.wukong_v1.J2Wukong
import j2.board.wukong_v1_quad.J2WukongQuadSoc
import j2.vendor.xilinx.Artix7MemoryBackend

object Generate_WukongQuad extends App {
  require(args.isEmpty, "Generate_WukongQuad takes no arguments")
  private val romHex = Generate.romHex("wukong-v1-quad")
  private val output = sys.env.getOrElse("J2_SPINAL_OUT", "../build/wukong-v1-quad/rtl")
  private val config = Artix7MemoryBackend.configure(Generate.config(output))
  config.generateVerilog(
    new J2Wukong(
      J2WukongQuadSoc.clockHz,
      () => new J2WukongQuadSoc(romHex, Generate.littleEndian),
      "j2_wukong_v1_quad"
    )
  )
}
