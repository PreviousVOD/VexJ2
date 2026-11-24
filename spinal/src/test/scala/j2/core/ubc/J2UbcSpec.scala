package j2.core.ubc

import spinal.core._
import spinal.core.sim._

class J2UbcSpec extends munit.FunSuite {
  test("firmware register constants match the hardware layout") {
    assertEquals(
      java.nio.file.Files.readString(java.nio.file.Paths.get("../sw/include/j2_ubc_regs.h")),
      J2UbcRegisters.header
    )
  }

  for (ase <- Seq(false, true)) test(s"SH-2A UBC ase=$ase registers, match qualifiers and flags") {
    SimConfig.withVerilator.compile(new J2Ubc(ase)).doSim { dut =>
      val bus = dut.io.bus
      bus.PSEL       #= 0; bus.PENABLE #= false; bus.PWRITE #= false
      bus.PADDR      #= 0; bus.PWDATA  #= 0; bus.PSTRB      #= 0; bus.PPROT #= 1
      dut.io.observe #= true
      dut.io.instruction.valid #= false; dut.io.instruction.payload #= 0
      dut.io.data.valid        #= false; dut.io.data.address        #= 0; dut.io.data.data #= 0
      dut.io.data.size         #= 0; dut.io.data.write              #= false
      dut.clockDomain.clockSim #= false
      def edge(count: Int = 1): Unit = for (_ <- 0 until count) {
        dut.clockDomain.clockSim #= true; sleep(5)
        dut.clockDomain.clockSim #= false; sleep(5)
      }
      dut.clockDomain.assertReset(); edge(3); dut.clockDomain.deassertReset(); edge(2)
      def access(offset: Int, value: Option[Long] = None, strobes: Int = 15): Long = {
        bus.PADDR   #= offset; bus.PWRITE             #= value.nonEmpty
        bus.PWDATA  #= value.getOrElse(0L); bus.PSTRB #= strobes
        bus.PSEL    #= 1; bus.PENABLE                 #= false; edge()
        bus.PENABLE #= true; sleep(1)
        assert(!bus.PSLVERR.toBoolean)
        val result = bus.PRDATA.toLong
        edge(); bus.PSEL #= 0; bus.PENABLE #= false; sleep(1)
        result
      }
      def wr(offset: Int, value: Long, strobes: Int = 15): Unit = {
        val word =
          if (!ase && (offset == 0xa0 || offset == 0xb0)) (value & 0xffffL) << 16 else value
        access(offset, Some(word), strobes); ()
      }
      def instruction(pc: Long, before: Long, after: Long): Unit = {
        dut.io.instruction.payload #= pc; dut.io.instruction.valid #= true; sleep(1)
        assertEquals(dut.io.matches.before.toLong, before)
        assertEquals(dut.io.matches.after.toLong, after)
        edge(); dut.io.instruction.valid #= false; sleep(1)
      }
      val status = if (ase) 0xf0 else 0xc0
      val flag0  = if (ase) 0x20L else 0x8000L
      assertEquals(access(0), 0L); assertEquals(access(0xc0), 0L)
      wr(0, 0x12345678L); wr(0, 0xaabbccddL, 4)
      assertEquals(access(0), 0x12bb5678L)
      wr(0, 0xffffffffL, 0); assertEquals(access(0), 0x12bb5678L)
      wr(0x70, 0xffffffffL); if (!ase) assertEquals(access(0x70), 0L)
      wr(0xa0, 0xffffffffL)
      assertEquals(access(0xa0), if (ase) 0x10ffL else 0x30ff0000L)
      wr(0, 0x100); wr(4, 0); wr(0xa0, 0x54 | (if (ase) 0 else 0x2000))
      instruction(0x100, 0, 0) // disarmed requests still record comparison flags
      assertEquals(access(status) & flag0, flag0)
      wr(status, 0xffffffffL); assertEquals(access(status) & flag0, flag0) // W0C
      wr(status, 0, 0); assertEquals(access(status) & flag0, flag0)
      wr(status, 0); assertEquals(access(status), 0L)
      if (ase) wr(0xcc, 1) else wr(0xa0, 0x54)
      instruction(0x102, 0, 0); instruction(0x100, 1, 0)
      wr(0xc0, 0xffffffffL)
      assertEquals(access(0xc0), if (ase) 0xe0L else 0x8060L)
      instruction(0x100, 0, 1)
      wr(0, 0xffffffffL); wr(4, 0); instruction(0x100, 0, 0)
      wr(4, 0xffffffffL); instruction(0x100, 0, 1)
      dut.io.observe #= false; instruction(0x100, 0, 0); dut.io.observe #= true
      // All disabled groups and I-bus-only selection must be inert.
      for (bbr <- Seq(0x14, 0x44, 0x50, 0x94)) {
        wr(0xa0, bbr); instruction(0x100, 0, 0)
      }
      wr(0, 0x1003); wr(4, 0); wr(8, 0xa5a5a5a5L); wr(12, 0)
      for (size <- 0 to 2; write <- Seq(false, true)) {
        wr(0xa0, 0x1060 | (if (write) 8 else 4) | (size + 1))
        dut.io.data.address #= (0x1003 & ~((1 << size) - 1))
        dut.io.data.size    #= size; dut.io.data.write        #= write
        dut.io.data.data    #= 0xa5a5a5a5L; dut.io.data.valid #= true; sleep(1)
        assertEquals(dut.io.matches.after.toLong, 1L)
        dut.io.data.data #= 0xa5a5a5a4L; sleep(1)
        assertEquals(dut.io.matches.after.toLong, 0L)
        dut.io.data.valid #= false
      }
      wr(12, 1); dut.io.data.valid #= true; sleep(1)
      assertEquals(dut.io.matches.after.toLong, 1L)
      // Hardware-set wins a simultaneous W0C, respecting byte enables.
      wr(status, 0); dut.io.data.valid #= false; sleep(1)
      assertEquals(access(status) & flag0, flag0)
      wr(0xa0, 0x1064); dut.io.data.valid #= true; sleep(1)
      assertEquals(dut.io.matches.after.toLong, 0L) // DBE requires explicit size
      dut.io.data.valid #= false
      if (ase) {
        wr(0xa0, 0); wr(0xcc, 0x3fc); wr(0xc0, 0x80)
        wr(0x20, 0); wr(0x24, 0xffffffffL)
        instruction(0x200, 0, 4)
        wr(0x24, 0); wr(0x20, 0xffffffffL)
        for (n <- 3 until 10) {
          wr(n * 16, 0x200 + n * 2)
          instruction(0x200 + n * 2, 1L << n, 0)
        }
        assertEquals(access(0xf0) & 0xff00L, 0xff00L)
        wr(0xcc, 0xffffffffL); assertEquals(access(0xcc), 0x3ffL)
      }
      dut.clockDomain.assertReset(); edge(3)
      dut.clockDomain.deassertReset(); edge()
      assertEquals(access(status), 0L); assertEquals(access(0xa0), 0L)
    }
  }
}
