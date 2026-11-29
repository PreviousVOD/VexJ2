package j2.core

import j2.bus._
import spinal.core._
import spinal.core.sim._
import spinal.lib._
import scala.collection.mutable
import spinal.lib.bus.wishbone.Wishbone
import scala.language.postfixOps

class J2ResetPluginSpec extends munit.FunSuite {
  class Probe(primary: Boolean) extends Component {
    val io: Io = new Io
    class Io extends Bundle {
      val littleEndian: Bool = in Bool ()
      val request: Bool      = in Bool ()
      val vector: UInt       = in UInt (32 bits)
      val inReset: Bool      = out Bool ()
      val ibus: Wishbone     = master(J2Wishbone())
      val dbus: Wishbone     = master(J2Wishbone())
    }
    val cpu: J2Core = new J2Core(J2CoreConfig(exposeDebug = false))
    cpu.io.littleEndian := io.littleEndian
    cpu.io.resetRequest := io.request
    cpu.io.resetVector := (if (primary) { U(0, 32 bits) }
                           else { io.vector })
    cpu.io.interrupts := 0
    cpu.io.nmi        := True
    io.inReset        := cpu.coreClock.isResetActive.pull()
    val instruction: J2AhbToWishbone = new J2AhbToWishbone
    val data: J2AhbToWishbone        = new J2AhbToWishbone
    J2Ahb.connect(cpu.io.ibus, instruction.io.ahb)
    J2Ahb.connect(cpu.io.dbus, data.io.ahb)
    io.ibus <> instruction.io.wb
    io.dbus <> data.io.wb
  }

  for (primary <- Seq(true, false))
    test(s"reset plugin primary=$primary drains fetch/TAS, retains pulses, and boots its vector") {
      val compiled = SimConfig.withVerilator
        .withConfig(
          SpinalConfig(defaultConfigForClockDomains =
            ClockDomainConfig(
              resetActiveLevel = if (primary) { LOW }
              else { HIGH }
            )
          )
        )
        .compile(new Probe(primary))
      for (atomic <- Seq(false, true); pulse <- Seq(false, true)) compiled.doSim { dut =>
        dut.io.littleEndian #= false
        dut.io.request      #= !primary
        dut.io.vector       #= 0x1000
        val initialTable = if (primary) 0L else 0x1000L
        val memory = mutable.Map[Long, Long](
          0L -> 0x100L,
          4L -> 0x800L,
          0x1000L -> 0x100L,
          0x1004L -> 0x800L,
          0x2000L -> 0x200L,
          0x2004L -> 0x900L,
          0x100L -> 0xd001401bL,
          0x104L -> 0xaffe0009L,
          0x108L -> 0x300L,
          0x200L -> 0xaffe0009L,
          0x300L -> 0L
        )
        val buses = Seq(dut.io.ibus, dut.io.dbus)
        for (bus <- buses) { bus.ACK #= false; bus.ERR #= false; bus.DAT_MISO #= 0 }
        dut.clockDomain.clockSim #= false
        def edge(): Unit = {
          dut.clockDomain.clockSim #= true; sleep(5)
          dut.clockDomain.clockSim #= false; sleep(5)
        }
        dut.clockDomain.assertReset(); edge(); edge()
        dut.clockDomain.deassertReset()
        if (!primary) {
          for (_ <- 0 until 8) {
            edge()
            assert(dut.io.inReset.toBoolean)
            assert(buses.forall(b => !b.STB.toBoolean))
          }
        }
        dut.io.request #= false
        for (_ <- 0 until 4) edge()
        assert(!dut.io.inReset.toBoolean)
        val waits         = Array(0, 0)
        val reads         = mutable.ArrayBuffer.empty[Long]
        var injected      = false
        var writes        = 0
        var requestCycles = 0
        def step(inject: Boolean): Unit = {
          for ((bus, port) <- buses.zipWithIndex) {
            bus.ACK #= false
            if (bus.CYC.toBoolean && bus.STB.toBoolean) {
              val address = bus.ADR.toLong
              if (
                inject && !injected &&
                ((atomic && port == 1 && address == 0x300) || (!atomic && port == 0))
              ) {
                dut.io.littleEndian #= true
                dut.io.request      #= true
                dut.io.vector       #= 0x2000
                injected = true
              }
              if (waits(port) == 7) {
                if (bus.WE.toBoolean) {
                  var value = memory.getOrElse(address, 0L)
                  for (lane <- 0 until 4 if (bus.SEL.toInt & (1 << lane)) != 0) {
                    val mask = 255L << (lane * 8)
                    value = (value & ~mask) | (bus.DAT_MOSI.toLong & mask)
                  }
                  memory(address) = value
                  writes += 1
                } else if (port == 1) { reads += address }
                bus.DAT_MISO #= memory.getOrElse(address, 0L)
                bus.ACK      #= true
                waits(port) = 0
              } else { waits(port) += 1 }
            }
          }
          edge()
          if (injected) {
            requestCycles += 1
            if (pulse && requestCycles == 1) { dut.io.request #= false }
          }
        }
        var cycles = 0
        while (!dut.io.inReset.toBoolean && cycles < 2000) { step(true); cycles += 1 }
        assert(injected && dut.io.inReset.toBoolean, "request must eventually assert local reset")
        assertEquals(reads.take(2).toSeq, Seq(initialTable, initialTable + 4))
        assertEquals(writes, if (atomic) 1 else 0)
        assertEquals(memory(0x300L), if (atomic) 0x80000000L else 0L)
        assert(buses.forall(b => !b.STB.toBoolean && !b.LOCK.toBoolean))
        if (!pulse) {
          for (_ <- 0 until 8) {
            step(false)
            assert(dut.io.inReset.toBoolean, "level request holds reset")
          }
        }
        // The new image is LE. Start in the lower half of its first fetch word.
        val table = if (primary) 0L else 0x2000L
        memory(table)     = 0x02020000L // PC = 0x202
        memory(table + 4) = 0x00090000L // SP = 0x900
        memory(0x200L)    = 0xffff12e0L // poison, MOV #0x12,R0
        memory(0x204L)    = 0x3470062fL // ADD #0x34,R0; MOV.L R0,@-R15
        memory(0x208L)    = 0xfeaf0900L // BRA .; NOP
        reads.clear()
        dut.io.request #= false
        cycles = 0
        while (!memory.contains(0x8fcL) && cycles < 1000) { step(false); cycles += 1 }
        val nextTable = if (primary) 0L else 0x2000L
        assertEquals(reads.take(2).toSeq, Seq(nextTable, nextTable + 4))
        assertEquals(memory.get(0x8fcL), Some(0x46000000L), "LE fetch, reset PC/SP and stack store")
        // System reset dominates the local sequencer and also resets the bus adapters.
        dut.clockDomain.assertReset(); edge(); edge()
        assert(dut.io.inReset.toBoolean)
        assert(buses.forall(b => !b.STB.toBoolean && !b.LOCK.toBoolean))
      }
    }

  test("addressed bytes, sign extension and store lanes survive a strap change during a bus wait") {
    val compiled = SimConfig.withVerilator.compile(new Probe(primary = true))
    for (little <- Seq(false, true)) compiled.doSim { dut =>
      dut.io.littleEndian #= little
      dut.io.request      #= false
      dut.io.vector       #= 0
      val buses = Seq(dut.io.ibus, dut.io.dbus)
      for (bus <- buses) { bus.ACK #= false; bus.ERR #= false; bus.DAT_MISO #= 0 }
      val code = Seq(
        0xe103, 0x4118, 0xe204, 0x4218, // R1 = 0x300, R2 = 0x400
        0x6014, 0x1200, 0x6014, 0x1201, 0x6014, 0x1202, 0x6014, 0x1203, // four MOV.B
        0x71fc, 0x6015, 0x1204, 0x6015, 0x1205, // two MOV.W
        0x71fc, 0x6012, 0x1206, // MOV.L
        0xe055, 0x2100, 0x7102, 0xd002, 0x2101, // store 55 at +0, 1234 at +2
        0x1207, 0xaffe, 0x0009
      )
      val memory = mutable.Map[Long, Long](
        0L -> (if (little) 0x00010000L else 0x100L),
        4L -> (if (little) 0x00080000L else 0x800L),
        0x300L -> 0x800123f4L
      )
      // PC-relative literal of the MOV.L at byte offset 46.
      memory(0x138L) = if (little) 0x34120000L else 0x1234L
      for ((op, i) <- code.zipWithIndex) {
        val address  = 0x100L + (i / 2) * 4
        val physical = if (little) ((op & 255) << 8) | (op >> 8) else op
        memory(address) = memory.getOrElse(address, 0L) | (physical.toLong << (16 - (i % 2) * 16))
      }
      def edge(): Unit = {
        dut.clockDomain.clockSim #= true; sleep(5)
        dut.clockDomain.clockSim #= false; sleep(5)
      }
      dut.clockDomain.clockSim #= false
      dut.clockDomain.assertReset(); edge(); edge(); dut.clockDomain.deassertReset()
      val waits   = Array(0, 0)
      var toggled = false
      var cycles  = 0
      while (!memory.contains(0x41cL) && cycles < 3000) {
        for ((bus, port) <- buses.zipWithIndex) {
          bus.ACK #= false
          if (bus.CYC.toBoolean && bus.STB.toBoolean) {
            val address = bus.ADR.toLong & ~3L
            if (port == 1 && address == 0x300L && !toggled) {
              dut.io.littleEndian #= !little
              toggled = true
            }
            if (waits(port) == 3) {
              val old = memory.getOrElse(address, 0L)
              bus.DAT_MISO #= old
              if (bus.WE.toBoolean) {
                val mask = (0 until 4)
                  .filter(i => (bus.SEL.toInt & (1 << i)) != 0)
                  .map(i => 255L << (i * 8))
                  .sum
                memory(address) = (old & ~mask) | (bus.DAT_MOSI.toLong & mask)
              }
              bus.ACK #= true
              waits(port) = 0
            } else waits(port) += 1
          }
        }
        edge()
        cycles += 1
      }
      assert(toggled)
      // Physical bus words written by MOV.L for each sign-extended operand.
      val expected =
        if (little)
          Seq(0x80ffffffL, 0x01000000L, 0x23000000L, 0xf4ffffffL, 0x80010000L, 0x23f4ffffL,
            0x800123f4L, 0x34120000L)
        else
          Seq(0xffffff80L, 1L, 0x23L, 0xfffffff4L, 0xffff8001L, 0x23f4L, 0x800123f4L, 0x1234L)
      assertEquals(expected.indices.map(i => memory(0x400L + 4 * i)).toList, expected.toList)
      assertEquals(memory(0x300L), if (little) 0x55013412L else 0x55011234L)
    }
  }
}
