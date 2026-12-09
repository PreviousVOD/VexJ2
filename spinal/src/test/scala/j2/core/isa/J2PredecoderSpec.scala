package j2.core.isa

import j2.core.isa.J2Isa
import spinal.core._
import spinal.core.sim._

class J2PredecoderSpec extends munit.FunSuite {
  test("generated patterns match the ISA definitions") {
    assertEquals(
      J2PredecodeEntry.entries.map(_.pattern).toSet,
      J2Isa.instructions.map(_.pattern).toSet
    )
  }

  test("legal instructions forbidden in a delay slot match REJ09B0171 section 6") {
    val forbidden = Set("BF", "BT", "BRA", "BSR", "JMP", "JSR", "RTS", "RTE",
      "TRAPA", "BF/S", "BT/S", "BRAF", "BSRF")
    for (instruction <- 0 to 0xffff) {
      J2Isa.decode(instruction) match {
        case J2DecodeResult.Legal(opcode) =>
          assertEquals(J2PredecodeEntry.isDelaySlotIllegal(instruction),
            forbidden(opcode.name.takeWhile(_ != ' ')), f"0x$instruction%04x")
        case _ => // A reserved encoding is illegal in every slot.
      }
    }
  }

  test("all 16-bit encodings produce the reference ROM address") {
    SimConfig.withVerilator.compile(new J2Predecoder).doSim { dut =>
      for (instruction <- 0 to 0xffff) {
        val expected = J2PredecodeEntry.find(instruction)
        dut.io.instruction #= instruction
        sleep(1)
        assertEquals(
          expected.isDefined,
          J2Isa.legal(instruction),
          f"ISA legality 0x$instruction%04x"
        )
        assertEquals(dut.io.legal.toBoolean, expected.isDefined, f"legality 0x$instruction%04x")
        expected.foreach { entry =>
          assertEquals(
            dut.io.firstLine.toBigInt,
            j2.core.microcode.J2MicrocodeData.entries(entry.address),
            f"direct first operation 0x$instruction%04x"
          )
        }
        assertEquals(
          dut.io.delaySlotIllegal.toBoolean,
          J2PredecodeEntry.isDelaySlotIllegal(instruction),
          f"delay-slot rule 0x$instruction%04x"
        )
        assertEquals(
          dut.io.address.toInt,
          expected.map(_.address).getOrElse(0),
          f"address 0x$instruction%04x"
        )
      }
    }
  }
}
