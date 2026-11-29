package j2.periph

import spinal.core.sim._
import scala.collection.mutable.ArrayBuffer

class J2I2CSpec extends munit.FunSuite {
  private class Rig(val dut: j2_i2c) {
    val b: j2.bus.apb.Apb4                  = dut.io.bus
    var pullClock: Boolean                  = false
    var pullData: Boolean                   = false
    var monitor: (Boolean, Boolean) => Unit = (_, _) => ()
    def scl: Boolean                        = !pullClock && !dut.io.sclDriveLow.toBoolean
    def sda: Boolean                        = !pullData && !dut.io.sdaDriveLow.toBoolean
    def tick(): Unit = {
      sleep(1)
      monitor(scl, sda)
      dut.io.scl #= scl
      dut.io.sda #= sda
      sleep(2)
      dut.clockDomain.clockSim #= true
      sleep(3)
      dut.clockDomain.clockSim #= false
      sleep(2)
    }
    def waitCycles(n: Int): Unit = (0 until n).foreach(_ => tick())
    def until(condition: => Boolean): Unit = {
      var remaining = 12000
      while (!condition && remaining > 0) {
        tick()
        remaining -= 1
      }
      assert(condition, "timed out waiting for j2_i2c")
    }
    b.PSEL                   #= 0
    b.PENABLE                #= false
    b.PWRITE                 #= false
    b.PSTRB                  #= 0
    b.PPROT                  #= 0
    b.PADDR                  #= 0
    b.PWDATA                 #= 0
    dut.clockDomain.clockSim #= false
    dut.clockDomain.assertReset()
    waitCycles(4)
    dut.clockDomain.deassertReset()
    waitCycles(5)

    def access(
        offset: Int,
        writing: Boolean,
        value: Int = 0,
        lanes: Int = 8,
        error: Boolean = false
    ): Int = {
      b.PADDR   #= offset
      b.PWRITE  #= writing
      b.PWDATA  #= value.toLong << 24
      b.PSTRB   #= (if (writing) lanes else 0)
      b.PSEL    #= 1
      b.PENABLE #= false
      tick()
      b.PENABLE #= true
      sleep(1)
      assert(b.PREADY.toBoolean)
      assertEquals(b.PSLVERR.toBoolean, error)
      val result = b.PRDATA.toLong
      assertEquals(result & 0xffffff, 0L)
      tick()
      b.PSEL    #= 0
      b.PENABLE #= false
      (result >>> 24).toInt
    }
    def write(offset: Int, value: Int): Unit = access(offset, true, value)
    def read(offset: Int): Int               = access(offset, false)
    def flags(mask: Int): Unit               = until((read(0x10) & mask) == mask)

    // Independent external controller. Hold each level past the input synchronizers.
    def low(): Unit  = { pullClock = true; waitCycles(12) }
    def high(): Unit = { pullClock = false; until(scl); waitCycles(12) }
    def start(): Unit = {
      pullData = false
      high()
      pullData = true
      waitCycles(12)
      low()
    }
    def stop(): Unit = {
      pullData = true
      waitCycles(12)
      high()
      pullData = false
      waitCycles(12)
    }
    def wireBit(value: Boolean): Boolean = {
      pullData = !value
      waitCycles(12)
      high()
      val sample = sda
      low()
      sample
    }
    def sendBits(value: Int): Unit =
      for (bit <- 7 to 0 by -1) wireBit(((value >> bit) & 1) != 0)
    def send(value: Int): Boolean = {
      sendBits(value)
      !wireBit(true)
    }
    def receive(ack: Boolean): Int = {
      var value = 0
      for (_ <- 0 until 8) value = value * 2 + (if (wireBit(true)) 1 else 0)
      wireBit(!ack)
      value
    }
  }

  // A wire-level EEPROM peer records address/data and supplies two bytes after a repeated START.
  private class Peer(r: Rig) {
    val frames: ArrayBuffer[(Int, Boolean)] = ArrayBuffer.empty[(Int, Boolean)]
    val received: Seq[Int]                  = Seq(0xa6, 0x59)
    var starts: Int                         = 0
    var stops: Int                          = 0
    var nack: Boolean                       = false
    var ticks: Int                          = 0
    val rises: ArrayBuffer[Int]             = ArrayBuffer.empty[Int]
    val dataHolds: ArrayBuffer[Int]         = ArrayBuffer.empty[Int]
    val dataSetups: ArrayBuffer[Int]        = ArrayBuffer.empty[Int]
    private var lowSince                    = 0
    private var dataChange                  = -1
    private var oldDriveLow                 = false
    private var oldClock                    = true
    private var oldData                     = true
    private var inFrame                     = false
    private var bits                        = 0
    private var word                        = 0
    private var frame                       = 0
    private var sending                     = false
    def observe(clock: Boolean, data: Boolean): Unit = {
      ticks += 1
      val driveLow = r.dut.io.sdaDriveLow.toBoolean
      if (!clock && oldClock) lowSince = ticks
      if (!clock && driveLow != oldDriveLow) {
        dataChange = ticks
        dataHolds += ticks - lowSince
      }
      if (clock && !oldClock && dataChange >= lowSince) dataSetups += ticks - dataChange
      oldDriveLow = driveLow
      if (clock && oldClock && data != oldData) {
        inFrame = !data
        if (data) stops += 1 else starts += 1
        bits    = 0
        frame   = 0
        word    = 0
        sending = false
      }
      if (inFrame && clock && !oldClock) {
        rises += ticks
        if (bits == 8) {
          frames += ((word, !data))
          if (sending && data) inFrame = false
        } else word = (word << 1) | (if (data) 1 else 0)
        bits += 1
      }
      if (inFrame && !clock && oldClock) {
        if (bits == 9) {
          if (frame == 0) sending = (word & 1) != 0
          frame += 1
          bits = 0
          word = 0
        }
        r.pullData =
          if (bits == 8) !sending && !nack
          else sending && frame <= received.size && ((received(frame - 1) >> (7 - bits)) & 1) == 0
      }
      oldClock = clock
      oldData  = data
    }
    r.monitor = observe
  }

  private lazy val compiled                = SimConfig.withVerilator.compile(new j2_i2c)
  private def run(body: Rig => Unit): Unit = compiled.doSim(d => body(new Rig(d)))

  test("APB reset map, holes, write strobes, protected SDA and internal reset") {
    run { r =>
      val reset = (0 to 0x20 by 4).map(r.read)
      assertEquals(reset.toList, List(0, 0x7d, 0x38, 0, 0, 0, 255, 255, 0))
      r.access(1, true, 0xff, error = true)
      r.access(0x24, false, error   = true)
      for (lanes <- 0 until 8) r.access(0, true, 0xff, lanes)
      assertEquals(r.read(0), 0)
      r.write(0, 0x80)
      r.write(4, 0x50)
      assert(r.sda)
      r.write(4, 0x40)
      assert(!r.sda)
      r.write(4, 0x62)
      r.waitCycles(5)
      assert(r.sda && r.scl)
      r.write(4, 0x7d)
      r.write(0x14, 0xa5)
      r.write(0x20, 0xff)
      r.write(0x1c, 0xef)
      assertEquals(r.read(0x14), 0xa4)
      assertEquals(r.read(0x20), 1)
      assertEquals(r.read(0x1c), 255)
    }
  }

  test("buffered write, clock stretch, repeated START, ACK then final NACK and STOP before read") {
    run { r =>
      val peer = new Peer(r)
      r.write(0x0c, 0xfc)
      r.write(0, 0xb0)
      r.write(4, 0xbd)
      r.write(0x18, 0xa0)
      r.flags(0x80)
      r.pullClock = true
      r.write(0x18, 0x17)
      r.waitCycles(900)
      assert(peer.frames.isEmpty)
      r.pullClock = false
      r.flags(0xc0)
      assertEquals(peer.frames.toList, List((0xa0, true), (0x17, true)))
      assertEquals(r.dut.io.interrupt.toInt & 3, 3)
      r.write(4, 0xbd)
      r.write(0x18, 0xa1)
      r.flags(0xc0)
      r.write(0x10, 0xbf)
      r.write(0, 0xa0)
      r.write(0x10, 0x7f)
      r.read(0x1c)
      r.flags(0x20)
      assertEquals(r.dut.io.interrupt.toInt & 4, 4)
      r.waitCycles(900)
      assertEquals(peer.frames.size, 4)
      assert(r.dut.io.sclDriveLow.toBoolean)
      r.write(0, 0xe0)
      r.write(0x0c, 0xfd)
      assertEquals(r.read(0x1c), 0xa6)
      r.flags(0x20)
      r.write(4, 0x3d)
      r.flags(0x08)
      assertEquals(r.read(0x1c), 0x59)
      assertEquals(
        peer.frames.toList,
        List((0xa0, true), (0x17, true), (0xa1, true), (0xa6, true), (0x59, false))
      )
      assertEquals((peer.starts, peer.stops), (2, 1))
      assertEquals(r.read(4) & 0x80, 0)
      assertEquals(r.dut.io.interrupt.toInt, 16)
      r.write(0x10, 0xf7)
      r.tick()
      assertEquals(r.dut.io.interrupt.toInt, 0)
    }
  }

  test("all CKS selections produce the manual's SCL period with either noise filter") {
    val divisors = Seq(64, 72, 84, 92, 100, 108, 120, 124, 256, 288, 336, 368, 400, 432, 480, 496)
    run { r =>
      for (filter <- 0 to 1; (divisor, code) <- divisors.zipWithIndex) {
        val peer = new Peer(r)
        r.write(0x20, filter)
        r.write(0, 0xb0 | code)
        r.write(4, 0xbd)
        r.write(0x18, 0xa0)
        // APB is idle after the write. Free-running PCLK must clock the whole frame.
        r.waitCycles(11 * divisor)
        assertEquals(peer.frames.toList, List((0xa0, true)))
        assertEquals(r.read(0x10) & 0xc0, 0xc0)
        val lowClocks  = divisor / 2
        val holdClocks = (lowClocks + 3) / 4
        assert(peer.dataHolds.size >= 3)
        assertEquals(peer.dataHolds.min, holdClocks, s"SDA hold at CKS=$code, NF2CYC=$filter")
        assert(peer.dataHolds.max <= holdClocks + 1, s"late data at CKS=$code")
        assert(peer.dataSetups.min >= lowClocks - holdClocks - 1, s"short SDA setup at CKS=$code")
        assertEquals(peer.starts, 1)
        assertEquals(
          peer.rises.sliding(2).map(edges => edges(1) - edges(0)).toList,
          List.fill(8)(divisor),
          s"CKS=$code filter=$filter"
        )
        // Let the byte boundary stretch past the divider expiry before supplying bit 7.
        val setupCount = peer.dataSetups.size
        r.write(0x18, 0x55)
        r.flags(0xc0)
        assertEquals(peer.frames.toList, List((0xa0, true), (0x55, true)))
        assert(peer.dataSetups(setupCount) >= lowClocks - holdClocks - 1)
        r.write(4, 0x3d)
        r.flags(8)
        r.write(0x10, 0)
      }
    }
  }

  test("single-byte controller read stops clocking after the final NACK") {
    run { r =>
      val peer = new Peer(r)
      r.write(0, 0xb0)
      r.write(4, 0xbd)
      r.write(0x18, 0xa1)
      r.flags(0xc0)
      r.write(0x10, 0xbf)
      r.write(0, 0xe0)
      r.write(0x10, 0x7f)
      r.write(0x0c, 1)
      r.read(0x1c)
      r.flags(0x20)
      r.waitCycles(800)
      assertEquals(peer.rises.size, 18)
      assertEquals(peer.frames.toList, List((0xa1, true), (0xa6, false)))
      r.write(4, 0x3d)
      r.flags(8)
      assertEquals(r.read(0x1c), 0xa6)
    }
  }

  test("unobserved status survives W0C, ACKE clear permits transmission past NACK") {
    run { r =>
      val peer = new Peer(r)
      peer.nack = true
      r.write(0, 0xb0)
      r.write(0x10, 0)
      assertEquals(r.read(0x10), 0x80)
      r.write(0x10, 0)
      assertEquals(r.read(0x10), 0)
      r.write(4, 0xbd)
      r.write(0x18, 0xa0)
      r.flags(0x80)
      r.write(0x18, 0x3e)
      r.flags(0xc0)
      assertEquals(peer.frames.toList, List((0xa0, false), (0x3e, false)))
      assertEquals(r.read(0x10) & 0x10, 0)
      assertEquals(r.read(0x0c) & 2, 2)
      r.write(4, 0x3d)
      r.flags(8)
    }
  }

  test("NF2CYC requires two or three consecutive peripheral-clock samples") {
    run { r =>
      r.write(0, 0x80)
      for (filter <- 0 to 1; width <- 1 to 3) {
        r.write(0x20, filter)
        r.b.PADDR #= 4
        r.pullData = true
        r.waitCycles(width)
        r.pullData = false
        val busy = (0 until 10).map { _ =>
          r.tick()
          (r.b.PRDATA.toLong & 0x80000000L) != 0
        }
        assertEquals(busy.contains(true), width >= 2 + filter)
      }
    }
  }

  test("target accepts table 33.18 minimum input timings at 32 MHz") {
    run { r =>
      r.write(0, 0x80)
      r.write(0x14, 0x74)
      // Rounded up to PCLK cycles: period 32, high 13, low 15, data setup 2.
      for (filter <- 0 to 1; (low, high) <- Seq((19, 13), (15, 17))) {
        r.write(0x20, filter)
        r.pullData = true // Initial START hold.
        r.waitCycles(3)
        r.pullClock = true
        r.waitCycles(low)
        r.pullClock = false
        r.waitCycles(3)
        r.pullData = false // STOP setup.
        r.waitCycles(5)
        r.pullData = true // Bus free to next START.
        r.waitCycles(high - 8)
        r.pullClock = true
        r.pullData = false
        r.waitCycles(low)
        r.pullClock = false
        r.waitCycles(3)
        r.pullData = true // Repeated START setup, after a partial address.
        r.waitCycles(high - 3)
        for (bit <- 7 to 0 by -1) {
          r.pullClock = true
          r.pullData = ((0x74 >> bit) & 1) != 0 // Change SDA on SCL falling (zero hold).
          r.waitCycles(low - 2)
          r.pullData = !r.pullData // Present the correct bit two clocks before SCL rising.
          r.waitCycles(2)
          r.pullClock = false
          r.waitCycles(high)
        }
        r.pullClock = true
        r.pullData = false
        r.waitCycles(low)
        assert(!r.sda)
        r.pullClock = false
        r.waitCycles(high)
        r.pullClock = true
        r.waitCycles(low)
        assertEquals(r.read(0x1c), 0x74)
        r.pullData = true
        r.waitCycles(low)
        r.pullClock = false
        r.waitCycles(3)
        r.pullData = false // STOP
        r.waitCycles(5)
      }
    }
  }

  test("NACK halts queued data with ACKE, arbitration loss releases the bus") {
    run { r =>
      val peer = new Peer(r)
      peer.nack = true
      r.write(0, 0xb0)
      r.write(0x0c, 0x14)
      r.write(4, 0xbd)
      r.write(0x18, 0xb0)
      r.flags(0x80)
      r.write(0x18, 0x42)
      r.flags(0x10)
      assertEquals(r.read(0x0c) & 2, 2)
      assertEquals(r.dut.io.interrupt.toInt, 8)
      r.waitCycles(900)
      assertEquals(peer.frames.toList, List((0xb0, false)))
      r.write(4, 0x3d)
      r.flags(8)
      r.write(0x10, 0)
      r.write(4, 0xbd)
      r.write(0x18, 0xff)
      // The competing controller drives bit 7 low before the first rising clock edge.
      r.until(!r.scl)
      r.waitCycles(10)
      r.pullData = true
      r.flags(4)
      assertEquals(r.read(0) & 0x30, 0)
      assert(!r.dut.io.sclDriveLow.toBoolean && !r.dut.io.sdaDriveLow.toBoolean)
      assertEquals(r.dut.io.interrupt.toInt, 8)
    }
  }

  test("software reset cancels a stretched transfer and permits a fresh START") {
    run { r =>
      val peer = new Peer(r)
      r.write(0, 0xb0)
      r.write(0x0c, 0xfc)
      r.write(4, 0xbd)
      r.write(0x18, 0xa0)
      r.flags(0x80)
      r.pullClock = true
      r.waitCycles(100)
      r.write(4, 0x7f)
      r.waitCycles(5)
      assert(!r.dut.io.sclDriveLow.toBoolean && !r.dut.io.sdaDriveLow.toBoolean)
      assertEquals(r.read(0x10), 0)
      assertEquals(r.dut.io.interrupt.toInt, 0)
      assertEquals(r.read(0x0c), 0xfc)
      r.pullClock = false
      r.write(4, 0x7d)
      r.waitCycles(10)
      r.write(0, 0xb0)
      r.write(4, 0xbd)
      r.write(0x18, 0x54)
      r.flags(0xc0)
      r.write(4, 0x3d)
      r.flags(8)
      assertEquals(peer.frames.toList, List((0x54, true)))
    }
  }

  test("target receives the next eight bits before stretching and samples ACKBT after service") {
    run { r =>
      for (filter <- 0 to 1) {
        r.write(0x20, filter)
        r.write(0x14, 0x74)
        r.write(0, 0x80)
        r.write(0x0c, 0x28) // RXI and STPI
        r.start()
        assert(r.send(0x74))
        assert(!r.dut.io.sclDriveLow.toBoolean, "must accept payload while the address is unread")
        r.sendBits(0xa6)
        r.pullClock = false
        r.pullData = false
        r.waitCycles(200)
        assert(!r.scl)
        assertEquals(r.dut.io.interrupt.toInt, 4)
        r.write(0x0c, 0x29) // NACK this byte.
        assertEquals(r.read(0x1c), 0x74)
        r.high()
        assert(r.sda, "ninth clock must carry the programmed NACK")
        r.low()
        r.stop()
        assertEquals(r.read(0x10), 0x2a) // RDRF, STOP, AAS
        assertEquals(r.dut.io.interrupt.toInt, 20)
        assertEquals(r.read(0x1c), 0xa6)
        r.write(0x10, 0)
        r.tick()
        assertEquals(r.dut.io.interrupt.toInt, 0)
      }
    }
  }

  test("target permits STOP with an unread ACKed byte and ignores subsequent unaddressed traffic") {
    run { r =>
      r.write(0x14, 0x74)
      r.write(0, 0x80)
      r.start()
      assert(r.send(0))
      assertEquals(r.read(0x1c), 0)
      assert(r.send(0x5a))
      assert(!r.dut.io.sclDriveLow.toBoolean, "STOP must be possible before firmware reads ICDRR")
      r.stop()
      assertEquals(r.read(0x10), 0x2b)
      r.write(0x10, 0x20) // Keep RDRF.
      r.start()
      assert(!r.send(0x68))
      assert(!r.send(0x74))
      r.stop()
      assertEquals(r.read(0x10), 0x20)
      assertEquals(r.read(0x1c), 0x5a)
    }
  }

  test("target transmitter samples NACK with ACKE clear and transmits the queued byte") {
    run { r =>
      r.write(0x14, 0x74)
      r.write(0, 0x80)
      r.write(0x0c, 0xd8) // TXI, TEI, NAKI, STPI
      r.start()
      assert(r.send(0x75))
      assertEquals(r.dut.io.interrupt.toInt, 1)
      r.write(0x18, 0x5a)
      r.flags(0x80)
      r.write(0x18, 0xa5)
      assertEquals(r.receive(ack = false), 0x5a)
      assertEquals(r.read(0x0c) & 2, 2)
      assertEquals(r.read(0x10) & 0x50, 0) // No TEND while a byte is queued, no NACKF.
      assertEquals(r.receive(ack = true), 0xa5)
      r.flags(0xc0)
      assertEquals(r.dut.io.interrupt.toInt, 3)
      r.write(0x10, 0xbf) // Clear TEND; finish per section 19.4.4.
      r.write(0, 0x80)
      r.pullClock = false
      r.waitCycles(16)
      assert(!r.scl, "wait for the dummy ICDRR read")
      r.read(0x1c)
      r.until(r.scl)
      r.low()
      r.stop()
      assertEquals(r.read(0x10) & 0x18, 8)
    }
  }

  test("target transmit end can be serviced before the ninth falling edge") {
    run { r =>
      r.write(0x14, 0x74)
      r.write(0, 0x80)
      r.start()
      assert(r.send(0x75))
      r.write(0x18, 0x69)
      val bits = (0 until 8).map(_ => r.wireBit(true))
      assertEquals(bits.foldLeft(0)((word, bit) => word * 2 + (if (bit) 1 else 0)), 0x69)
      r.pullData = true
      r.high()
      r.flags(0xc0)
      r.write(0x10, 0xbf)
      r.write(0, 0x80)
      r.read(0x1c)
      r.low()
      assert(!r.dut.io.sclDriveLow.toBoolean)
      r.stop()
      assertEquals(r.read(0x10) & 8, 8)
    }
  }

  test("target reset during a receive stretch releases the pads and accepts a new address frame") {
    run { r =>
      r.write(0x14, 0x74)
      r.write(0, 0x80)
      r.start()
      assert(r.send(0x74))
      r.sendBits(0x55)
      r.pullData = false
      r.pullClock = false
      r.waitCycles(20)
      assert(!r.scl)
      r.write(4, 0x7f)
      r.waitCycles(12)
      assert(r.scl && r.sda)
      assertEquals(r.read(0x10), 0)
      r.write(4, 0x7d)
      r.start()
      assert(r.send(0x74))
      assertEquals(r.read(0x1c), 0x74)
      r.stop()
    }
  }

  test("external controller addresses target, handles stretching, writes and reads") {
    run { r =>
      r.write(0, 0x80)
      r.write(0x14, 0x74)
      r.write(0x0c, 0xfc)
      r.start()
      assert(!r.send(0x68))
      r.stop()
      assertEquals(r.read(0x10), 0)
      r.start()
      assert(r.send(0x74))
      assertEquals(r.read(0x10) & 0x23, 0x22)
      assert(!r.dut.io.sclDriveLow.toBoolean)
      assertEquals(r.read(0x1c), 0x74)
      assert(r.send(0x96))
      assertEquals(r.read(0x1c), 0x96)
      r.start()
      assert(r.send(0x75))
      assertEquals(r.read(0) & 0x30, 0x10)
      assert(r.dut.io.sclDriveLow.toBoolean)
      r.write(0x18, 0x59)
      assertEquals(r.receive(ack = true), 0x59)
      r.write(0x18, 0xe7)
      assertEquals(r.receive(ack = false), 0xe7)
      r.stop()
      assertEquals(r.read(0x10) & 0x58, 0x58)
      r.write(0x10, 0)
      r.start()
      assert(r.send(0))
      assertEquals(r.read(0x1c), 0)
      assertEquals(r.read(0x10) & 3, 3)
      r.stop()
    }
  }
}
