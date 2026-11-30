package j2.periph

import j2.bus.{AhbMemoryDriver, J2Ahb, J2Apb, J2ReadCache, J2ReadCacheConfig}
import j2.bus.ahb5.Ahb5
import j2.bus.apb.Apb4
import spinal.lib._
import spinal.core._
import spinal.core.sim._
import scala.collection.mutable.ArrayBuffer
import scala.language.postfixOps

class J2CachedFlashFixture(baseAddress: BigInt = 0x10000000L) extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val control: Apb4       = slave(J2Apb())
    val cacheControl: Apb4  = slave(J2Apb())
    val xip: Ahb5           = slave(J2Ahb.subordinate())
    val pauseRefill: Bool   = in Bool ()
    val spi: J2SpiFlashPins = new J2SpiFlashPins
  }
  private val cache = new J2ReadCache(
    J2ReadCacheConfig(baseAddress = baseAddress, rangeBytes = 0x100000)
  )
  private val flash = new J2SpiFlash
  io.xip <> cache.io.bus
  io.cacheControl <> cache.io.control
  io.control <> flash.io.control
  flash.io.xip.cmd.valid      := cache.io.refill.cmd.valid
  flash.io.xip.cmd.address    := cache.io.refill.cmd.address - U(baseAddress, 32 bits)
  flash.io.xip.cmd.length     := cache.io.refill.cmd.length
  cache.io.refill.cmd.ready   := flash.io.xip.cmd.ready
  cache.io.refill.rsp.valid   := flash.io.xip.rsp.valid && !io.pauseRefill
  cache.io.refill.rsp.payload := flash.io.xip.rsp.payload
  flash.io.xip.rsp.ready      := cache.io.refill.rsp.ready && !io.pauseRefill
  cache.io.hold               := flash.io.readHold
  cache.io.invalidate         := flash.io.invalidate
  flash.io.readBusy           := cache.io.busy
  io.spi <> flash.io.spi
}

class J2SpiFlashSpec extends munit.FunSuite {
  private def idle(bus: Apb4): Unit = {
    bus.PSEL  #= 0; bus.PENABLE #= false; bus.PWRITE #= false
    bus.PADDR #= 0; bus.PWDATA  #= 0; bus.PSTRB      #= 0; bus.PPROT #= 0
  }

  private def startApb(
      bus: Apb4,
      tick: () => Unit,
      address: Int,
      write: Boolean,
      data: Long,
      mask: Int
  ): Unit = {
    bus.PADDR #= address; bus.PWRITE                #= write; bus.PWDATA #= data
    bus.PSTRB #= (if (write) mask else 0); bus.PSEL #= 1; bus.PENABLE    #= false
    tick()
    bus.PENABLE #= true
    sleep(1)
  }

  private def finishApb(bus: Apb4, tick: () => Unit, error: Boolean = false): Long = {
    var cycles = 0
    while (!bus.PREADY.toBoolean && cycles < 100) { tick(); cycles += 1 }
    assert(cycles < 100, "APB transfer timed out")
    assertEquals(bus.PSLVERR.toBoolean, error)
    val result = bus.PRDATA.toLong
    tick()
    idle(bus)
    tick()
    result
  }

  test("mode-0 flash changes MISO on falling edges without shifting JEDEC ID") {
    SimConfig.withVerilator.compile(new J2CachedFlashFixture).doSim { dut =>
      idle(dut.io.control)
      idle(dut.io.cacheControl)
      dut.io.spi.data.read     #= 0xf
      dut.io.pauseRefill       #= false
      dut.clockDomain.clockSim #= false
      var previousClock = false
      var bits          = 0
      var command       = 0
      val commands      = ArrayBuffer.empty[Int]
      def flashPins(): Unit = {
        val clk = dut.io.spi.clk.toBoolean

        if (dut.io.spi.cs.toBoolean) {
          bits    = 0
          command = 0
          dut.io.spi.data.read #= 0xf
        } else if (!previousClock && clk) {
          command = ((command << 1) | (if ((dut.io.spi.data.write.toInt & 1) != 0) 1 else 0)) & 255
          bits += 1
          if (bits % 8 == 0) commands += command
        } else if (previousClock && !clk && bits >= 8) {
          // Real mode-0 flash launches bit 23 just after the command's final
          // falling edge, before the first rising edge of the response byte.
          val index = bits - 8
          dut.io.spi.data.read #= (if (index < 24 && ((0xef4014 >> (23 - index)) & 1) != 0) 0xf
                                   else 0xd)
        }
        previousClock = clk
      }
      def tick(): Unit = {
        dut.clockDomain.clockSim #= false
        sleep(5)
        flashPins()
        dut.clockDomain.clockSim #= true
        sleep(5)
        flashPins()
      }
      val xip = new AhbMemoryDriver(dut.io.xip, () => tick())
      xip.init()
      dut.clockDomain.assertReset()
      for (_ <- 0 until 4) tick()
      dut.clockDomain.deassertReset()
      tick()

      def access(write: Boolean, value: Int = 0, mask: Int = 15, error: Boolean = false): Long = {
        startApb(dut.io.control, () => tick(), 0, write, value, mask)
        finishApb(dut.io.control, () => tick(), error)
      }
      access(true, 0x881, mask = 0) // Empty writes must not enqueue commands.
      access(true, 0x881, mask = 1, error  = true)
      access(true, 0x881, mask = 12, error = true)
      for (_ <- 0 until 40) tick()
      assert(dut.io.spi.cs.toBoolean)
      assert(commands.isEmpty)
      access(true, 0x881, mask = 3) // Low-halfword command: assert CS0
      access(true, 0x39f) // read/write 0x9f
      for (_ <- 0 until 3) access(true, 0x300)
      access(true, 0x800) // release CS0
      for (_ <- 0 until 200) tick()
      val response = (0 until 4).map(_ => access(false))
      assertEquals(commands.toSeq, Seq(0x9f, 0, 0, 0))
      assert(response.forall(value => (value & 0x80000000L) == 0), "missing SPI response")
      assertEquals(response.drop(1).map(_ & 255), Seq(0xefL, 0x40L, 0x14L))
    }
  }

  for (baseAddress <- Seq(0x10000000L, 0x24000100L)) {
    test(
      s"quad refills at ${baseAddress.toHexString}: ways, control serialization and invalidation"
    ) {
      SimConfig.withVerilator.compile(new J2CachedFlashFixture(baseAddress)).doSim { dut =>
        idle(dut.io.control)
        idle(dut.io.cacheControl)
        dut.io.spi.data.read     #= 15
        dut.io.pauseRefill       #= false
        dut.clockDomain.clockSim #= false
        var previousClock      = false
        var previousCs         = true
        var clocks             = 0
        var opcode             = 0
        var address            = 0L
        var salt               = 0
        var checking           = false
        val reads              = ArrayBuffer.empty[Long]
        def byte(a: Long): Int = (((a * 37) ^ (a >> 7) ^ 0xa5).toInt & 255) ^ salt
        def expected(a: Long): Long =
          (0 until 4).foldLeft(0L)((v, i) => v | (byte((a & ~3L) + i).toLong << (8 * i)))
        def pins(): Unit = {
          val clk = dut.io.spi.clk.toBoolean
          val cs  = dut.io.spi.cs.toBoolean
          if (checking && !previousCs && cs)
            assert(clocks >= 84, "refill ended before 32 payload bytes")
          if (cs) {
            clocks = 0; opcode = 0; address = 0
            dut.io.spi.data.read #= 15
          } else if (!previousClock && clk) {
            val data = dut.io.spi.data.write.toInt
            if (clocks < 8) opcode = (opcode << 1) | (data & 1)
            else if (clocks < 14) {
              address = (address << 4) | (data & 15)
              if (clocks == 13) {
                assertEquals(opcode, 0xeb)
                reads += address
              }
            }
            clocks += 1
          } else if (previousClock && !clk && clocks >= 20) {
            val nibble = clocks - 20
            val data   = byte(address + nibble / 2)
            dut.io.spi.data.read #= (if (nibble % 2 == 0) data >> 4 else data & 15)
          }
          previousClock = clk
          previousCs    = cs
        }
        def tick(): Unit = {
          dut.clockDomain.clockSim #= false; sleep(5); pins()
          dut.clockDomain.clockSim #= true; sleep(5); pins()
          sleep(1)
        }
        val xip = new AhbMemoryDriver(dut.io.xip, () => tick())
        xip.init()
        dut.clockDomain.assertReset()
        for (_ <- 0 until 4) tick()
        dut.clockDomain.deassertReset()
        tick()
        checking = true
        def mapped(a: Long): Long = a - 0x10000000L + baseAddress
        def read(a: Long, pauseCycles: Int = 0): Unit = {
          dut.io.pauseRefill #= (pauseCycles > 0)
          xip.start(mapped(a), size = 0)
          for (_ <- 0 until pauseCycles) {
            xip.tick()
            assert(!dut.io.xip.HREADYOUT.toBoolean, "response escaped backpressure")
          }
          dut.io.pauseRefill #= false
          assertEquals(xip.finish().toLong, expected(a))
          for (_ <- 0 until 12) tick()
        }
        read(0x1000001c)
        for (offset <- 0 until 32 by 2) read(0x10000000L + offset)
        assertEquals(reads.toSeq, Seq(0L), "hits must not assert SPI CS")
        read(0x10000800)
        read(0x10000000)
        assertEquals(reads.toSeq, Seq(0L, 0x800L))

        // Start a control write while a miss is already on the serial bus.
        xip.start(mapped(0x10000100))
        var cycles = 0
        while (dut.io.spi.cs.toBoolean && cycles < 100) { xip.tick(); cycles += 1 }
        assert(!dut.io.spi.cs.toBoolean)
        startApb(dut.io.control, () => xip.tick(), 0x44, true, 0x02ff01ebL, 15)
        cycles = 0
        while (!dut.io.xip.HREADYOUT.toBoolean && cycles < 1500) {
          assert(!dut.io.control.PREADY.toBoolean, "control write overtook the refill")
          xip.tick()
          cycles += 1
        }
        assert(cycles < 1500)
        assert(!dut.io.control.PREADY.toBoolean)
        assertEquals(xip.finish().toLong, expected(0x100))
        while (!dut.io.control.PREADY.toBoolean && cycles < 1500) { xip.tick(); cycles += 1 }
        assert(cycles < 1500)
        assert(dut.io.spi.cs.toBoolean, "control changed configuration before CS release")
        finishApb(dut.io.control, () => xip.tick())
        salt = 0x5a // Model a flash update via the control path.
        for (_ <- 0 until 3) tick()
        val before = reads.size
        read(0x10000000)
        read(0x10000800)
        read(0x10000100)
        assertEquals(reads.size, before + 3, "control write did not invalidate cached data")

        // Hold the generic response while the SPI receive FIFO fills. No word
        // may be lost or overwritten when the burst consumer resumes.
        read(0x10000140, pauseCycles = 500)

        // Explicit software invalidation also reaches the cache in front of XIP.
        startApb(dut.io.cacheControl, () => tick(), 0, true, 1, 15)
        finishApb(dut.io.cacheControl, () => tick())
        salt ^= 0x25
        val beforeExplicit = reads.size
        read(0x10000100)
        assertEquals(reads.size, beforeExplicit + 1)

        startApb(dut.io.control, () => tick(), 4, false, 0, 0)
        finishApb(dut.io.control, () => tick())
        val beforeStatus = reads.size
        read(0x10000100)
        assertEquals(reads.size, beforeStatus, "control reads must not invalidate")
      }
    }
  }
}
