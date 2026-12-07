package j2

import j2.board.atk_s6_pro.J2AtkS6Pro
import j2.soc.J2SocConfig

object Generate_AtkS6Pro extends App {
  Generate.config(sys.env("J2_SPINAL_OUT")).generateVerilog(
    new J2AtkS6Pro(sys.env("J2_ROM_HEX"), J2SocConfig.littleEndian(sys.env))
  )
}
