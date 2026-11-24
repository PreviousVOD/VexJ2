package j2.periph

import spinal.core.sim._
import scala.collection.mutable
import scala.language.reflectiveCalls
import j2.bus.apb.Apb4
import scala.collection.mutable.Queue

class J2MailboxSpec extends munit.FunSuite {
  class Rig(val dut: J2Mailbox) {
    val b: Apb4 = dut.io.bus
    b.PSEL                   #= 0
    b.PENABLE                #= false
    b.PWRITE                 #= false
    b.PADDR                  #= 0
    b.PWDATA                 #= 0
    b.PSTRB                  #= 0
    b.PPROT                  #= 0
    dut.clockDomain.clockSim #= false
    def tick(count: Int = 1): Unit = for (_ <- 0 until count) {
      dut.clockDomain.clockSim #= true
      sleep(5)
      dut.clockDomain.clockSim #= false
      sleep(5)
    }
    def reset(): Unit = {
      b.PSEL    #= 0
      b.PENABLE #= false
      dut.clockDomain.assertReset()
      tick(3)
      dut.clockDomain.deassertReset()
      sleep(1)
    }
    reset()
    def peek(address: Int): Long = {
      b.PADDR #= address
      sleep(1)
      b.PRDATA.toLong
    }
    def transfer(
        address: Int,
        write: Boolean = false,
        data: Long = 0,
        mask: Int = 15,
        setupCycles: Int = 1
    ): Long = {
      b.PADDR   #= address
      b.PWRITE  #= write
      b.PWDATA  #= data
      b.PSTRB   #= (if (write) mask else 0)
      b.PSEL    #= 1
      b.PENABLE #= false
      tick(setupCycles)
      b.PENABLE #= true
      sleep(1)
      assert(b.PREADY.toBoolean)
      assert(!b.PSLVERR.toBoolean, "mailbox accesses must not fault")
      val result = b.PRDATA.toLong
      tick()
      b.PSEL    #= 0
      b.PENABLE #= false
      sleep(1)
      result
    }
    def write(address: Int, data: Long, mask: Int = 15): Unit =
      transfer(address, write = true, data = data, mask = mask)
    def read(address: Int): Long = transfer(address)
    def irq: Int                 = dut.io.interrupt.toBigInt.toInt
  }

  private lazy val compiled                = SimConfig.withVerilator.compile(new J2Mailbox)
  private def run(body: Rig => Unit): Unit = compiled.doSim(d => body(new Rig(d)))

  test("software register header matches hardware definitions") {
    assertEquals(
      java.nio.file.Files.readString(java.nio.file.Paths.get("../sw/include/j2_mailbox_regs.h")),
      MailboxRegisters.registerHeader
    )
  }

  test("bank decode, read-only fields, byte strobes, invalid accesses and reset") {
    run { r =>
      for (core <- 0 until 4) {
        val base = core * 16
        assertEquals(r.read(base), 4L << 27)
        for (offset <- Seq(4, 8, 12)) assertEquals(r.read(base + offset), 0L)
        r.write(base, 0xffffffffL, 14)
        assertEquals(r.read(base), 4L << 27)
        r.write(base, 0xffffffffL, 1)
        assertEquals(r.read(base), (4L << 27) | 0xf1)
        r.write(base, 0, 0)
        assertEquals(r.read(base), (4L << 27) | 0xf1)
        r.write(base + 4, 0xffffffffL)
        assertEquals(r.read(base + 4), 0L)
        for (mask <- 0 until 15) r.write(base + 8, 0xdeadbeefL, mask)
        assertEquals(r.read(base + 4), 0L, "partial writes cannot enqueue or set overrun")
        r.write(base + 12, 0xffffffffL)
        assertEquals(r.read(base + 4), 0L)
      }
      for (address <- Seq(1, 5, 9, 13, 0x40, 0x100, 0x200, 0xffc)) {
        r.write(address, 0xffffffffL)
        assertEquals(r.read(address), 0L)
      }
      for (core <- 0 until 4) r.write(core * 16 + 8, core + 1)
      r.reset()
      for (core <- 0 until 4) {
        assertEquals(r.read(core * 16), 4L << 27)
        for (offset <- Seq(4, 8, 12)) assertEquals(r.read(core * 16 + offset), 0L)
      }
      assertEquals(r.irq, 0)
    }
  }

  test("overflow drops newest write, sticky W1C overrun is independent of watermark IF") {
    run { r =>
      r.write(0, 0xf1) // Suppress watermark events, including at full.
      val messages = Seq(0L, 0x80000000L, 0xffffffffL, 0x12345678L)
      for (word <- messages) r.write(8, word)
      assertEquals(r.read(4), 0x40L, "becoming full is not an overrun")
      r.write(8, 0xdeadbeefL, 0)
      r.write(8, 0xdeadbeefL, 1)
      assertEquals(r.read(4), 0x40L)
      r.write(8, 0xdeadbeefL)
      assertEquals(r.read(4), 0x42L)
      assertEquals(r.irq, 0, "overrun is diagnostic; IF alone controls IRQ")
      r.write(4, 2, 14)
      assertEquals(r.read(4), 0x42L)
      r.write(4, 1)
      assertEquals(r.read(4), 0x42L, "clearing IF leaves overrun intact")
      r.write(4, 2, 1)
      assertEquals(r.read(4), 0x40L, "overrun can clear while FIFO is full")
      r.write(8, 0xaabbccddL)
      r.write(0, 1)
      assertEquals(r.read(4), 0x43L)
      r.write(4, 3)
      assertEquals(r.read(4), 0x41L, "IF stays set above watermark; overrun clears")
      r.write(8, 0xdeadbeefL)
      for (word <- messages) {
        assertEquals(r.read(8), messages.last)
        assertEquals(r.read(12), word)
      }
      assertEquals(r.read(8), 0L)
      assertEquals(r.read(12), 0L)
      assertEquals(r.read(4), 3L, "drain does not acknowledge either sticky flag")
      r.write(4, 2)
      assertEquals(r.read(4), 1L)
      r.write(4, 1)
      assertEquals(r.read(4), 0L)
      assertEquals(r.irq, 0)
    }
  }

  test("strict watermark, masked capture, configuration changes and setup have no FIFO effects") {
    run { r =>
      r.write(0, 0x10)
      r.transfer(8, write = true, data = 11, setupCycles = 5)
      assertEquals(r.read(4), 0x10L, "count equal to threshold does not trigger")
      r.write(8, 22)
      assertEquals(r.read(4), 0x21L)
      assertEquals(r.irq, 0)
      r.write(0, 0x11)
      assertEquals(r.irq, 1)
      r.write(4, 1)
      assertEquals(r.read(4), 0x21L)
      r.write(12, 0)
      assertEquals(r.read(4), 0x21L)
      assertEquals(r.transfer(12, setupCycles = 7), 11L)
      assertEquals(r.read(4), 0x11L)
      r.write(4, 1)
      assertEquals(r.read(4), 0x10L)
      assertEquals(r.irq, 0)
      r.write(0, 1) // Lowering threshold tests committed configuration.
      assertEquals(r.read(4), 0x11L)
      assertEquals(r.irq, 1)
      r.write(0, 0x41)
      r.write(4, 1)
      assertEquals(r.read(4), 0x10L)
      assertEquals(r.read(12), 22L)
      r.write(0, 1)
      r.tick(5)
      assertEquals(r.read(4), 0L, "empty FIFO with watermark zero never triggers")
    }
  }

  for (depth <- Seq(1, 3, 4, 15))
    test(s"depth $depth: randomized FIFO/reference model, wrap, all banks and access strobes") {
      val cores = if (depth == 1) 32 else if (depth == 15) 1 else 4
      SimConfig.withVerilator.compile(new J2Mailbox(cores, depth)).doSim { dut =>
        val r = new Rig(dut)
        class Bank {
          val queue: Queue[Long] = mutable.Queue.empty[Long]
          var ie: Boolean        = false
          var watermark: Int     = 0
          var pending: Boolean   = false
          var overrun: Boolean   = false
          def cr: Long           = (depth.toLong << 27) | (watermark << 4) | (if (ie) 1 else 0)
          def sr: Long = (queue.size << 4) | (if (pending) 1 else 0) | (if (overrun) 2 else 0)
        }
        val banks  = Array.fill(cores)(new Bank)
        val random = new scala.util.Random(0x4d424f58 + depth)
        // Force several complete wrap cycles even at maximum depth.
        for (round <- 0 until 3; core <- 0 until cores) {
          for (i <- 0 until depth) r.write(core * 16 + 8, round * 100 + i)
          for (i <- 0 until depth) assertEquals(r.read(core * 16 + 12), (round * 100 + i).toLong)
          r.write(core * 16 + 4, 3)
        }
        for (_ <- 0 until 1800) {
          val core    = random.nextInt(cores)
          val bank    = banks(core)
          val offset  = Seq(0, 4, 8, 8, 8, 12)(random.nextInt(6))
          val writing = if (offset == 8) random.nextInt(5) != 0 else random.nextBoolean()
          val data    = random.nextLong() & 0xffffffffL
          val mask    = if (random.nextInt(4) == 0) random.nextInt(16) else 15
          val oldRead = offset match {
            case 0  => bank.cr
            case 4  => bank.sr
            case 8  => bank.queue.lastOption.getOrElse(0L)
            case 12 => bank.queue.headOption.getOrElse(0L)
          }
          val got = r.transfer(core * 16 + offset, writing, data, mask)
          if (!writing) assertEquals(got, oldRead)
          if (writing) {
            offset match {
              case 0 if (mask & 1) != 0 =>
                bank.ie        = (data & 1) != 0
                bank.watermark = ((data >> 4) & 15).toInt
              case 4 if (mask & 1) != 0 =>
                if ((data & 1) != 0) bank.pending = false
                if ((data & 2) != 0) bank.overrun = false
              case 8 if mask == 15 =>
                if (bank.queue.size == depth) bank.overrun = true
                else bank.queue.enqueue(data)
              case _ =>
            }
          } else if (offset == 12 && bank.queue.nonEmpty) bank.queue.dequeue()
          bank.pending ||= bank.queue.size > bank.watermark
          for ((model, i) <- banks.zipWithIndex) {
            assertEquals(r.peek(i * 16), model.cr)
            assertEquals(r.peek(i * 16 + 4), model.sr)
            assertEquals(r.peek(i * 16 + 8), model.queue.lastOption.getOrElse(0L))
            assertEquals(r.peek(i * 16 + 12), model.queue.headOption.getOrElse(0L))
          }
          val expectedIrq = banks.zipWithIndex.foldLeft(BigInt(0)) { case (bits, (m, i)) =>
            if (m.ie && m.pending) bits.setBit(i) else bits
          }
          assertEquals(dut.io.interrupt.toBigInt, expectedIrq)
        }
      }
    }
}
