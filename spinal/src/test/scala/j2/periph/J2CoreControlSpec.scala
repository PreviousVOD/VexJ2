package j2.periph

import spinal.core.sim._
import scala.language.reflectiveCalls

class J2CoreControlSpec extends munit.FunSuite {
  test("reset requests and vector registers honor lanes, reserved bits and global reset") {
    SimConfig.withVerilator.compile(new J2CoreControl(32)).doSim { dut =>
      val b = dut.io.bus
      b.PSEL                   #= 0
      b.PENABLE                #= false
      b.PWRITE                 #= false
      b.PADDR                  #= 0
      b.PWDATA                 #= 0
      b.PSTRB                  #= 0
      b.PPROT                  #= 0
      dut.clockDomain.clockSim #= false
      def tick(): Unit = {
        dut.clockDomain.clockSim #= true
        sleep(5)
        dut.clockDomain.clockSim #= false
        sleep(5)
      }
      def reset(): Unit = {
        dut.clockDomain.assertReset()
        tick(); tick()
        dut.clockDomain.deassertReset()
        sleep(1)
      }
      def read(address: Int): Long = {
        b.PADDR #= address
        sleep(1)
        b.PRDATA.toLong
      }
      def write(address: Int, value: Long, mask: Int = 15): Unit = {
        b.PADDR   #= address
        b.PWDATA  #= value
        b.PSTRB   #= mask
        b.PWRITE  #= true
        b.PSEL    #= 1
        b.PENABLE #= false
        tick()
        b.PENABLE #= true
        sleep(1)
        assert(b.PREADY.toBoolean && !b.PSLVERR.toBoolean)
        tick()
        b.PSEL    #= 0
        b.PENABLE #= false
      }
      reset()
      assertEquals(read(0), 0xfffffffeL)
      for (core <- 0 until 32) assertEquals(read(4 + 4 * core), 0L)
      write(0, 0, 0)
      assertEquals(read(0), 0xfffffffeL)
      for (lane <- 0 until 4) {
        write(0, 0, 1 << lane)
        assertEquals((read(0) >> (lane * 8)) & 255, 0L)
      }
      write(0, 1)
      assertEquals(read(0), 1L, "CPU0 uses the same reset hold as workers")
      assertEquals(dut.io.resetRequest.toLong, 1L)
      write(4, 0x80000003L)
      assertEquals(read(4), 0L, "CPU0 vector is fixed at zero")
      assertEquals(dut.io.resetVector(0).toLong, 0L)
      for (core <- 1 until 32) {
        write(4 + 4 * core, 0x80000000L + core * 8 + 3)
        assertEquals(read(4 + 4 * core), 0x80000000L + core * 8)
        write(4 + 4 * core, 0x12345678, 12)
        assertEquals(read(4 + 4 * core), 0x12340000L + core * 8)
        assertEquals(dut.io.resetVector(core).toLong, read(4 + 4 * core))
      }
      for (address <- Seq(1, 5, 132, 4092)) {
        write(address, 0xffffffffL)
        assertEquals(read(address), 0L)
      }
      reset()
      assertEquals(read(0), 0xfffffffeL)
      for (core <- 0 until 32) assertEquals(read(4 + 4 * core), 0L)
    }
  }
}
