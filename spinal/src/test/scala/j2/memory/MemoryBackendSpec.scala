package j2.memory

import j2.vendor.anlogic.Eg4MemoryBackend
import j2.vendor.xilinx.Artix7MemoryBackend
import j2.vendor.xilinx.Spartan6MemoryBackend
import java.nio.file.Files
import scala.jdk.CollectionConverters._
import spinal.core._
import scala.language.postfixOps

class MemoryBackendSpec extends munit.FunSuite {
  private val words = Vector.tabulate(256)(i => (BigInt(i) << 64) | BigInt(i * 0x10203L))

  private class Probe(async: Boolean = false) extends Component {
    val io: Io = new Io
    class Io extends Bundle {
      val address: UInt = in UInt (8 bits)
      val enable: Bool  = in Bool ()
      val write: Bool   = in Bool ()
      val data: Bits    = in Bits (8 bits)
      val rom: Bits     = out Bits (72 bits)
      val ram: Bits     = out Bits (8 bits)
    }
    val rom: Mem[Bits] = Mem(Bits(72 bits), 256)
    rom.setTechnology(ramBlock)
    rom.initBigInt(words)
    io.rom := (if (async) rom.readAsync(io.address) else rom.readSync(io.address, io.enable))
    val ram: Mem[Bits] = Mem(Bits(8 bits), 256)
    ram.setTechnology(ramBlock)
    ram.initBigInt(Seq.fill(256)(BigInt(0)))
    ram.write(io.address, io.data, io.write)
    io.ram := ram.readSync(io.address)
  }

  test("generation policy preserves ROM contents and keeps writable RAM inferred") {
    // Inferred is deliberately last: backend policy must not leak into later elaborations.
    for (backend <- Seq(Eg4MemoryBackend, Artix7MemoryBackend, Spartan6MemoryBackend, MemoryBackend.Inferred)) {
      val directory = Files.createTempDirectory("memory-backend-")
      backend
        .configure(SpinalConfig(targetDirectory = directory.toString))
        .generateVerilog(new Probe)
      val rtl   = Files.readString(directory.resolve("Probe.v"))
      val files = Files.list(directory)
      val mifs =
        try files.iterator().asScala.filter(_.toString.endsWith(".mif")).toVector
        finally files.close()
      backend match {
        case Eg4MemoryBackend =>
          assert(rtl.contains("EG_LOGIC_BRAM"))
          assert(rtl.replaceAll("\\s", "").contains(".DATA_WIDTH_A(72)"))
          assert(rtl.replaceAll("\\s", "").contains(".DATA_DEPTH_A(256)"))
          assert(rtl.replaceAll("\\s", "").contains(".IMPLEMENT(\"32K\")"))
          assert(rtl.contains("reg [7:0] ram [0:255]"))
          assertEquals(mifs.size, 1)
          val entry = "(?m)^([0-9a-f]+) : ([0-9a-f]+);$".r
          val image = entry
            .findAllMatchIn(Files.readString(mifs.head))
            .map { m =>
              Integer.parseInt(m.group(1), 16) -> BigInt(m.group(2), 16)
            }
            .toVector
          assertEquals(image, words.zipWithIndex.map { case (word, index) => index -> word })
          assert(rtl.contains(mifs.head.getFileName.toString))
        case Artix7MemoryBackend =>
          assertEquals("ram_style = \"block\"".r.findAllIn(rtl).length, 2)
          assert(!rtl.contains("EG_LOGIC_BRAM"))
          assert(mifs.isEmpty)
        case Spartan6MemoryBackend =>
          assert(rtl.contains("rom_style = \"block\""))
          assert(rtl.contains("ram_style = \"block\""))
          assert(!rtl.contains("RAMB8BWER"))
        case MemoryBackend.Inferred =>
          assert(!rtl.contains("ram_style") && !rtl.contains("EG_LOGIC_BRAM"))
          assert(mifs.isEmpty)
        case other => fail(s"Unexpected backend: $other")
      }
    }
  }

  test("Spartan-6 packs the 1 KiB byte bank into RAMB8BWER with word zero at INIT_00 bit zero") {
    class ByteBank extends Component {
      val address: UInt = in UInt (10 bits)
      val enable: Bool  = in Bool ()
      val write: Bool   = in Bool ()
      val data: Bits    = in Bits (8 bits)
      val result: Bits  = out Bits (8 bits)
      val bank: Mem[Bits] = Mem(Bits(8 bits), 1024)
      bank.setTechnology(ramBlock)
      bank.initBigInt(Vector.tabulate(1024)(i => BigInt((i * 37 + 11) & 255)))
      bank.write(address, data, write)
      result := bank.readSync(address, enable)
    }
    val directory = Files.createTempDirectory("spartan6-byte-bank-")
    Spartan6MemoryBackend.configure(SpinalConfig(targetDirectory = directory.toString))
      .generateVerilog(new ByteBank)
    val rtl = Files.readString(directory.resolve("ByteBank.v"))
    assert(rtl.contains("RAMB8BWER"))
    val init = """\.INIT_([0-9A-F]{2})\s*\(256'h([0-9a-fA-F]+)\)""".r
    val chunks = init.findAllMatchIn(rtl).map { m =>
      Integer.parseInt(m.group(1), 16) -> BigInt(m.group(2), 16)
    }.toMap
    assertEquals(chunks.size, 32)
    for (address <- 0 until 1024) {
      val byte = (chunks(address / 32) >> (8 * (address % 32))).toInt & 255
      assertEquals(byte, (address * 37 + 11) & 255)
    }
  }

  test("EG4 backend rejects an asynchronous block ROM instead of changing its latency") {
    val directory = Files.createTempDirectory("memory-backend-invalid-")
    val error = intercept[Exception] {
      Eg4MemoryBackend
        .configure(SpinalConfig(targetDirectory = directory.toString))
        .generateVerilog(new Probe(async = true))
    }
    assert(error.toString.contains("one synchronous read port"), error.toString)
  }
}
