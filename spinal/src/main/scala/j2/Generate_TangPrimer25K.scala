package j2

import j2.board.tang_primer_25k.{J2TangPrimer25K, J2TangPrimer25KSoc}

object Generate_TangPrimer25K extends App {
  Generate
    .config(sys.env("J2_SPINAL_OUT"))
    .generateVerilog(
      new J2TangPrimer25K(
        Generate.romHex("tang-primer-25k"),
        Generate.littleEndian,
        Generate.clockHz(J2TangPrimer25KSoc.clockHz)
      )
    )
}
