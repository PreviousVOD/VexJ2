package j2.core

import j2.bus._
import spinal.core._
import spinal.core.sim._
import spinal.lib._
import scala.collection.mutable
import spinal.lib.bus.wishbone.Wishbone
import scala.language.postfixOps

class J2DeviceAddressSpec extends munit.FunSuite {
  class Probe(interruptCount: Int = 6, resetVector: Long = 0) extends Component {
    def this(interruptCount: Int) = this(interruptCount, 0L)
    val io: Io = new Io
    class Io extends Bundle {
      val ibus: Wishbone           = master(J2Wishbone())
      val dbus: Wishbone           = master(J2Wishbone())
      val dataProt: Bits           = out Bits (4 bits)
      val dataAddress: UInt        = out UInt (32 bits)
      val instructionProt: Bits    = out Bits (4 bits)
      val instructionAddress: UInt = out UInt (32 bits)
    }
    val cpu: J2Core = new J2Core(J2CoreConfig(exposeDebug = false, interruptCount = interruptCount))
    cpu.io.littleEndian   := False
    cpu.io.resetRequest   := False
    cpu.io.resetVector    := resetVector
    cpu.io.interrupts     := 0
    cpu.io.nmi            := True
    io.dataProt           := cpu.io.dbus.address.HPROT
    io.dataAddress        := cpu.io.dbus.address.HADDR
    io.instructionProt    := cpu.io.ibus.address.HPROT
    io.instructionAddress := cpu.io.ibus.address.HADDR
    val instruction: J2AhbToWishbone = new J2AhbToWishbone
    val data: J2AhbToWishbone        = new J2AhbToWishbone
    J2Ahb.connect(cpu.io.ibus, instruction.io.ahb)
    J2Ahb.connect(cpu.io.dbus, data.io.ahb)
    io.ibus <> instruction.io.wb
    io.dbus <> data.io.wb
  }

  test("private reset-vector reads carry non-cacheable attributes") {
    SimConfig.withVerilator.compile(new Probe(resetVector = 0xe0000000L)).doSim { dut =>
      for (bus <- Seq(dut.io.ibus, dut.io.dbus)) {
        bus.ACK #= false; bus.ERR #= false; bus.DAT_MISO #= 0
      }
      dut.clockDomain.clockSim #= false
      def edge(): Unit = {
        dut.clockDomain.clockSim #= true; sleep(5)
        dut.clockDomain.clockSim #= false; sleep(5)
      }
      dut.clockDomain.assertReset(); edge(); edge(); dut.clockDomain.deassertReset()
      val seen = mutable.Set.empty[Long]
      for (_ <- 0 until 300) {
        val address = dut.io.dataAddress.toLong
        if (address == 0xe0000000L || address == 0xe0000004L) {
          seen += address
          assertEquals(dut.io.dataProt.toInt, 3)
        }
        for (bus <- Seq(dut.io.ibus, dut.io.dbus)) {
          bus.ACK      #= (bus.STB.toBoolean && bus.CYC.toBoolean)
          bus.DAT_MISO #= 0x00090009L
        }
        edge()
      }
      assertEquals(seen.toSet, Set(0xe0000000L, 0xe0000004L))
    }
  }

  test("relocated devices are non-cacheable and PPB has no legacy alias") {
    val compiled = SimConfig.withVerilator.compile(new Probe)
    for (programBase <- Seq(0x100L, 0x40000100L, 0x4ffffe00L, 0x50000100L))
      compiled.doSim { dut =>
        val addresses = Seq(0x40001000L, 0x4ffffffcL, 0x50000000L, 0x3ffffffcL, 0x80000100L,
          0xff001000L, 0xffffe000L, 0xe0000000L)
        val code = mutable.Map[Long, Int](programBase -> 0xd23e) // mov.l result pointer,r2
        val memory =
          mutable.Map[Long, Long](0L -> programBase, 4L -> 0x800L, (programBase + 0xfc) -> 0x500L)
        for ((address, i) <- addresses.zipWithIndex) {
          val pc      = programBase + 2 + i * 6
          val literal = programBase + 0x100 + i * 4
          code(pc)        = 0xd100 | ((literal - ((pc + 4) & ~3L)) / 4).toInt
          code(pc + 2)    = 0x6012 // mov.l @r1,r0
          code(pc + 4)    = 0x1200 | i // mov.l r0,@(i*4,r2)
          memory(literal) = address
          memory(address) = 0x12340000L + i
        }
        val end = programBase + 2 + addresses.size * 6
        code(end)     = 0xaffe
        code(end + 2) = 9
        val reads = mutable.Set.empty[Long]
        for (bus <- Seq(dut.io.ibus, dut.io.dbus)) {
          bus.ACK #= false; bus.ERR #= false; bus.DAT_MISO #= 0
        }
        dut.clockDomain.clockSim #= false
        def edge(): Unit = {
          dut.clockDomain.clockSim #= true; sleep(5)
          dut.clockDomain.clockSim #= false; sleep(5)
        }
        dut.clockDomain.assertReset(); edge(); edge(); dut.clockDomain.deassertReset()
        var cycles      = 0
        var privateSeen = false
        val waits       = Array(0, 0)
        while (!memory.contains(0x500L + (addresses.size - 1) * 4) && cycles < 5000) {
          if (dut.io.dataAddress.toLong == 0xe0000000L) {
            assertEquals(dut.io.dataProt.toInt, 3, "private PPB must also be non-cacheable")
            privateSeen = true
          }
          for ((bus, port) <- Seq(dut.io.ibus, dut.io.dbus).zipWithIndex) {
            bus.ACK #= false
            if (bus.STB.toBoolean && bus.CYC.toBoolean) {
              val address = bus.ADR.toLong
              if (port == 0) {
                val expected = if (address >= 0x40000000L && address <= 0x4fffffffL) 2 else 10
                assertEquals(
                  dut.io.instructionProt.toInt,
                  expected,
                  f"instruction HPROT at 0x$address%08x"
                )
              }
              if (port == 1 && addresses.contains(address)) {
                assert(address != 0xe0000000L, "private System Info escaped to the external bus")
                val expected = if (address == 0x40001000L || address == 0x4ffffffcL) 3 else 11
                assertEquals(dut.io.dataProt.toInt, expected, f"HPROT at 0x$address%08x")
              }
              if (waits(port) == 3) {
                if (port == 0) {
                  bus.DAT_MISO #= J2InstructionMemory.word(code.toMap, address)
                } else {
                  if (bus.WE.toBoolean) memory(address) = bus.DAT_MOSI.toLong
                  else reads += address
                  bus.DAT_MISO #= memory.getOrElse(address, 0L)
                }
                bus.ACK #= true
                waits(port) = 0
              } else waits(port) += 1
            }
          }
          edge(); cycles += 1
        }
        assert(cycles < 5000, "program did not complete")
        assert(privateSeen)
        for ((address, i) <- addresses.zipWithIndex) {
          val expected = if (address == 0xe0000000L) 0x00000100L else 0x12340000L + i
          assertEquals(memory.get(0x500L + i * 4), Some(expected))
          assertEquals(reads.contains(address), address != 0xe0000000L)
        }
      }
  }

  test("CPU executes PPB words while sharing the private fabric with data reads") {
    val compiled = SimConfig.withVerilator.compile(new Probe(interruptCount = 64))
    for (entry <- Seq(0xe0000910L, 0xe0010000L)) compiled.doSim { dut =>
      // Test executable registers and RAM. No interrupt input is asserted.
      // The private program loads System Info and returns.
      val code = mutable.Map[Long, Int](
        0x106L -> 0x2562,
        0x108L -> 0x7504,
        0x10cL -> 0x2562,
        0x114L -> 0x452b,
        0x116L -> 9,
        0x120L -> 0x2402,
        0x122L -> 0xaffe,
        0x124L -> 9
      )
      val memory = mutable.Map[Long, Long](0L -> 0x100L, 4L -> 0x800L)
      for (
        (pc, reg, literal, value) <- Seq(
          (0x100L, 4, 0x180L, 0x400L),
          (0x102L, 5, 0x184L, entry),
          (0x104L, 6, 0x188L, 0x60220009L), // mov.l @r2,r0; nop
          (0x10aL, 6, 0x18cL, 0x412b0009L), // jmp @r1; nop
          (0x10eL, 1, 0x190L, 0x120L),
          (0x110L, 2, 0x194L, 0xe0000000L),
          (0x112L, 5, 0x198L, entry)
        )
      ) {
        code(pc)        = 0xd000 | (reg << 8) | ((literal - ((pc + 4) & ~3L)) / 4).toInt
        memory(literal) = value
      }
      for (bus <- Seq(dut.io.ibus, dut.io.dbus)) {
        bus.ACK #= false; bus.ERR #= false; bus.DAT_MISO #= 0
      }
      dut.clockDomain.clockSim #= false
      def edge(): Unit = {
        dut.clockDomain.clockSim #= true; sleep(5)
        dut.clockDomain.clockSim #= false; sleep(5)
      }
      dut.clockDomain.assertReset(); edge(); edge(); dut.clockDomain.deassertReset()
      val privateFetches = mutable.Set.empty[Long]
      val waits          = Array(0, 0)
      var cycles         = 0
      while (!memory.contains(0x400L) && cycles < 5000) {
        val fetchAddress = dut.io.instructionAddress.toLong
        if ((fetchAddress & 0xf0000000L) == 0xe0000000L) {
          privateFetches += fetchAddress
          assertEquals(dut.io.instructionProt.toInt, 2)
        }
        for ((bus, port) <- Seq(dut.io.ibus, dut.io.dbus).zipWithIndex) {
          bus.ACK #= false
          if (bus.STB.toBoolean && bus.CYC.toBoolean) {
            val address = bus.ADR.toLong
            assert((address & 0xf0000000L) != 0xe0000000L, "PPB escaped onto a shared bus")
            if (waits(port) == 3) {
              if (port == 0) bus.DAT_MISO #= J2InstructionMemory.word(code.toMap, address)
              else {
                if (bus.WE.toBoolean) memory(address) = bus.DAT_MOSI.toLong
                bus.DAT_MISO #= memory.getOrElse(address, 0L)
              }
              bus.ACK #= true
              waits(port) = 0
            } else waits(port) += 1
          }
        }
        edge(); cycles += 1
      }
      assert(cycles < 5000, "private execution did not return")
      assertEquals(memory.get(0x400L), Some(0x00000100L))
      assert(privateFetches.contains(entry))
      assert(privateFetches.contains(entry + 4))
    }
  }

  test("CPU observes independent ASE and application instruction/data match flags") {
    SimConfig.withVerilator.compile(new Probe).doSim { dut =>
      val code                = mutable.Map.empty[Long, Int]
      val memory              = mutable.Map[Long, Long](0L -> 0x100L, 4L -> 0x800L)
      var pc                  = 0x100L
      var nextLiteral         = 0x300L
      def emit(op: Int): Unit = { code(pc) = op; pc += 2 }
      def literal(reg: Int, value: Long): Unit = {
        emit(0xd000 | (reg << 8) | ((nextLiteral - ((pc + 4) & ~3L)) / 4).toInt)
        memory(nextLiteral) = value; nextLiteral += 4
      }
      def write(address: Long, value: Long): Unit = {
        literal(1, address); literal(0, Integer.reverseBytes(value.toInt).toLong & 0xffffffffL);
        emit(0x2102)
      }
      literal(4, 0x400)
      write(0xe0000200L, 0x180); write(0xe00002a0L, 0x54); write(0xe00002ccL, 1)
      write(0xe0000300L, 0x180); write(0xe00003a0L, 0x54L)
      write(0xe0000310L, 0xe00002f0L); write(0xe0000318L, 0x20000000L); write(0xe00003b0L, 0x1067L)
      assert(pc < 0x17c)
      emit(0xa000 | (((0x180 - (pc + 4)) / 2).toInt & 0xfff)); emit(9)
      pc = 0x180
      emit(0xe74d)
      literal(1, 0xe00002f0L); emit(0x6012); emit(0x2402)
      literal(1, 0xe00003c0L); emit(0x6012); emit(0x1401)
      emit(0xaffe); emit(9)
      for (bus <- Seq(dut.io.ibus, dut.io.dbus)) {
        bus.ACK #= false; bus.ERR #= false; bus.DAT_MISO #= 0
      }
      dut.clockDomain.clockSim #= false
      def edge(): Unit = {
        dut.clockDomain.clockSim #= true; sleep(5)
        dut.clockDomain.clockSim #= false; sleep(5)
      }
      dut.clockDomain.assertReset(); edge(); edge(); dut.clockDomain.deassertReset()
      var cycles = 0
      val waits  = Array(0, 0)
      while (!memory.contains(0x404L) && cycles < 10000) {
        for ((bus, port) <- Seq(dut.io.ibus, dut.io.dbus).zipWithIndex) {
          bus.ACK #= false
          if (bus.STB.toBoolean && bus.CYC.toBoolean) {
            val address = bus.ADR.toLong
            assert((address & 0xf0000000L) != 0xe0000000L)
            if (waits(port) == 2) {
              if (port == 0) bus.DAT_MISO #= J2InstructionMemory.word(code.toMap, address)
              else {
                if (bus.WE.toBoolean) memory(address) = bus.DAT_MOSI.toLong
                bus.DAT_MISO #= memory.getOrElse(address, 0L)
              }
              bus.ACK #= true; waits(port) = 0
            } else waits(port) += 1
          }
        }
        edge(); cycles += 1
      }
      assert(cycles < 10000, "UBC diagnostic program did not complete")
      assertEquals(memory.get(0x400L), Some(0x20000000L))
      assertEquals(memory.get(0x404L), Some(0x00c00000L))
    }
  }
}
