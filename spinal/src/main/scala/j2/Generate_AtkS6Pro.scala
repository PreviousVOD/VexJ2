package j2

import j2.board.atk_s6_pro.{J2AtkS6Pro, J2AtkS6ProSoc}
import j2.memory.MemoryBackend
import j2.vendor.xilinx.Spartan6MemoryBackend

object Generate_AtkS6Pro extends App {
  require(args.isEmpty || args.sameElements(Array("--sim")), "expected no arguments or --sim")
  private val backend = if (args.isEmpty) Spartan6MemoryBackend else MemoryBackend.Inferred
  private val config  = backend.configure(Generate.config(sys.env("J2_SPINAL_OUT")))
  config.generateVerilog(
    new J2AtkS6Pro(
      Generate.romHex("atk-s6-pro"),
      Generate.littleEndian,
      Generate.clockHz(J2AtkS6ProSoc.clockHz),
      udiEnabled = sys.env.get("J2_ATK_UDI").contains("1")
    )
  )
}
