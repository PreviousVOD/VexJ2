package j2

import j2.board.wukong_v1.{J2Wukong, J2WukongSoc}
import j2.vendor.xilinx.XilinxMemoryBackend

object Generate_Wukong extends App {
  require(args.isEmpty, "Generate_Wukong takes no arguments")
  private val romHex = Generate.romHex("wukong-v1", sys.env.get("WUKONG_ROM_HEX"))
  private val output = sys.env.getOrElse("J2_SPINAL_OUT", "../build/wukong-v1/rtl")
  private val config = XilinxMemoryBackend.configure(Generate.config(output))
  Generate.core(config, exposeDebug = false)
  config.generateVerilog(
    new J2Wukong(J2WukongSoc.clockHz, () => new J2WukongSoc(romHex, Generate.littleEndian))
  )
}
