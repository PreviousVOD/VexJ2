package j2

import j2.board.tang_primer_25k.J2TangPrimer25K

object Generate_TangPrimer25K extends App {
  Generate.config(sys.env("J2_SPINAL_OUT")).generateVerilog(
    new J2TangPrimer25K(J2TangPrimer25K.config())
  )
}
