package j2.core

import j2.bus._
import spinal.core._
import spinal.core.sim._
import spinal.lib._
import scala.collection.mutable

class J2ResetControlSpec extends munit.FunSuite {
  class Probe extends Component {
    val io = new Bundle {
      val request, coreReset = in Bool ()
      val vector             = in UInt (32 bits)
      val ready              = out Bool ()
      val ibus, dbus         = master(J2Wishbone())
    }
    val cpu = ClockDomain.current.copy(reset = ClockDomain.current.isResetActive || io.coreReset)(
      new J2Core(J2CoreConfig(exposeDebug = false, resetControl = true))
    )
    cpu.io.interrupts   := 0
    cpu.io.nmi          := True
    cpu.io.resetRequest := io.request
    cpu.io.resetVector  := io.vector
    io.ready            := cpu.io.resetReady
    val instruction, data = new J2AhbToWishbone
    J2Ahb.connect(cpu.io.ibus, instruction.io.ahb)
    J2Ahb.connect(cpu.io.dbus, data.io.ahb)
    io.ibus <> instruction.io.wb
    io.dbus <> data.io.wb
  }
  test("private reset drains waited fetch and completes a TAS before reporting ready") {
    val compiled = SimConfig.withVerilator.compile(new Probe)
    for (atomic <- Seq(false, true)) compiled.doSim { dut =>
      dut.io.request   #= false
      dut.io.coreReset #= true
      dut.io.vector    #= 0x1000
      val memory = mutable.Map[Long, Long](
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
      dut.io.coreReset #= false
      val waits     = Array(0, 0)
      val dataReads = mutable.ArrayBuffer.empty[Long]
      var injected  = false
      var writes    = 0
      def step(inject: Boolean): Unit = {
        for ((bus, port) <- buses.zipWithIndex) {
          bus.ACK #= false
          if (bus.CYC.toBoolean && bus.STB.toBoolean) {
            val address = bus.ADR.toLong
            if (
              inject && !injected && ((atomic && port == 1 && address == 0x300) || (!atomic && port == 0))
            ) {
              dut.io.request #= true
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
              } else if (port == 1) dataReads += address
              bus.DAT_MISO #= memory.getOrElse(address, 0L)
              bus.ACK      #= true
              waits(port) = 0
            } else waits(port) += 1
          }
        }
        edge()
      }
      var cycles = 0
      while (!dut.io.ready.toBoolean && cycles < 2000) { step(inject = true); cycles += 1 }
      assert(injected && dut.io.ready.toBoolean)
      assertEquals(dataReads.take(2).toSeq, Seq(0x1000L, 0x1004L))
      assertEquals(writes, if (atomic) 1 else 0)
      assertEquals(memory(0x300L), if (atomic) 0x80000000L else 0L)
      for (_ <- 0 until 10) {
        step(inject = false)
        assert(buses.forall(b => !b.STB.toBoolean && !b.LOCK.toBoolean))
      }
      dut.io.coreReset #= true
      edge(); edge()
      dut.io.vector    #= 0x2000
      dut.io.request   #= false
      dut.io.coreReset #= false
      dataReads.clear()
      cycles = 0
      while (dataReads.size < 2 && cycles < 1000) { step(inject = false); cycles += 1 }
      assertEquals(dataReads.take(2).toSeq, Seq(0x2000L, 0x2004L))
    }
  }
}
