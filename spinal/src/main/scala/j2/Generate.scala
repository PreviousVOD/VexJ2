package j2

import j2.core.isa._
import j2.core.microcode._
import j2.core._
import spinal.core._

/** Shared generation settings and board-independent, simulation-friendly RTL. */
object Generate {
  def config(targetDirectory: String): SpinalConfig =
    SpinalConfig(targetDirectory = targetDirectory, mode = Verilog).withoutEnumString()

  def littleEndian: Boolean = sys.env.getOrElse("J2_ENDIAN", "big") match {
    case "big"    => false
    case "little" => true
    case other    => throw new IllegalArgumentException(s"Invalid J2_ENDIAN: $other")
  }

  def clockHz(default: Int): Int =
    sys.env.get("J2_CLOCK_HZ").fold(default)(s => Integer.decode(s).intValue)

  def romHex(board: String, alternate: Option[String] = None): String = {
    val build = if (littleEndian) "../build/little" else "../build"
    sys.env.get("J2_ROM_HEX").orElse(alternate).getOrElse(s"$build/$board/rom/boot.hex")
  }

  def core(config: SpinalConfig, exposeDebug: Boolean): Unit =
    config.generateVerilog(new J2Core(J2CoreConfig(exposeDebug = exposeDebug)))

  def main(args: Array[String]): Unit = {
    require(args.isEmpty, "Generate takes no arguments; use a board generator for board RTL")
    val config = Generate.config(sys.env.getOrElse("J2_SPINAL_OUT", "../build/spinal/verilog"))
    config.generateVerilog(new J2PipelineRegFile)
    core(config, exposeDebug = true)
    config.generateVerilog(new J2MicrocodeRom)
    config.generateVerilog(new J2Predecoder)
    config.generateVerilog(new J2MicrocodeTable)
    config.generateVerilog(new J2Microsequencer)
    config.generateVerilog(new J2Pipeline)
    config.generateVerilog(new J2Hazards)
    config.generateVerilog(new J2Datapath)
    config.generateVerilog(new J2Multiply)
  }
}
