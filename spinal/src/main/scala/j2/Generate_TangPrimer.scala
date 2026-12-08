package j2

import j2.board.tang_primer.{J2TangPrimer, J2TangPrimerSoc}
import j2.memory.MemoryBackend
import j2.vendor.anlogic.Eg4MemoryBackend

object Generate_TangPrimer extends App {
  require(args.isEmpty || args.sameElements(Array("--sim")), "expected no arguments or --sim")
  private val forFpga = args.isEmpty
  private val output = sys.env.getOrElse(
    "J2_SPINAL_OUT",
    if (forFpga) "../build/spinal/verilog-fpga" else "../build/spinal/verilog"
  )
  private val backend = if (forFpga) Eg4MemoryBackend else MemoryBackend.Inferred
  private val config  = backend.configure(Generate.config(output))
  Generate.core(config, exposeDebug = !forFpga)
  config.generateVerilog(
    new J2TangPrimer(
      romHex =
        if (forFpga) Generate.romHex("tang-primer")
        else sys.env.getOrElse("J2_ROM_HEX", "../build/verilog/xip/j2_validation_rom.hex"),
      littleEndian = Generate.littleEndian,
      clockHz      = Generate.clockHz(J2TangPrimerSoc.clockHz),
      udiIdcode    = J2TangPrimerSoc.udiIdcode(),
      forFpga      = forFpga,
      usePll       = J2TangPrimerSoc.usePll()
    )
  )
}
