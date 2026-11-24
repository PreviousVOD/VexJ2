package j2.bus

import j2.bus.ahb5._
import j2.bus.apb._
import j2.core.intc._
import j2.periph.J2Mailbox
import spinal.core._
import spinal.core.sim._
import spinal.lib._
import spinal.lib.bus.misc.SizeMapping
import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer
import scala.language.postfixOps

/** Real mailbox/BIU/APB/INTC composition driven by four pairs of synthetic I/D managers. */
class J2MailboxFabricSpec extends munit.FunSuite {
  class Probe extends Component {
    val io: Io = new Io
    class Io extends Bundle {
      val managers: Vec[Ahb5Master]           = Vec(slave(Ahb5Master(J2Ahb.config)), 8)
      val intc: Vec[Apb4]                     = Vec(slave(Apb4(Apb4Config(9, 32))), 4)
      val candidate: Vec[Flow[IntcCandidate]] = Vec(master(Flow(new IntcCandidate)), 4)
      val irq: Bits                           = out Bits (4 bits)
      val commit: Bool                        = out Bool ()
      val address: UInt                       = out UInt (12 bits)
      val write: Bool                         = out Bool ()
      val data: Bits                          = out Bits (32 bits)
    }
    val matrix: Ahb5RoutingMatrix = new Ahb5RoutingMatrix(
      J2Ahb.config,
      8,
      Seq(SizeMapping(0, 0x1000), SizeMapping(0x2000, 0x1000)),
      (0 until 8).map(i => if (i % 2 == 0) Set(0) else Set(0, 1))
    )
    matrix.io.managers <> io.managers
    val bius: IndexedSeq[J2Biu] = (0 until 2).map { i =>
      val biu = new J2Biu(J2Ahb.config, 8)
      biu.io.managers <> matrix.io.destinations(i)
      biu
    }
    bius(0).io.subordinate.HREADYOUT := True
    bius(0).io.subordinate.HRESP     := False
    bius(0).io.subordinate.HRDATA    := B(0x12345678L, 32 bits)
    val bridge: Ahb5ToApb4Bridge = new Ahb5ToApb4Bridge(J2Ahb.config, wordInvariantBigEndian = true)
    bridge.io.ahb <> bius(1).io.subordinate
    val apb: Apb4Matrix = new Apb4Matrix(bridge.apbConfig, Seq(SizeMapping(0x2000, 0x1000)))
    apb.io.input <> bridge.io.apb
    val ipc: J2Mailbox = new J2Mailbox(4, 4)
    J2Apb.connect(apb.io.outputs(0), ipc.io.bus)
    io.irq     := ipc.io.interrupt
    io.commit  := ipc.io.bus.fire
    io.address := ipc.io.bus.PADDR
    io.write   := ipc.io.bus.PWRITE
    io.data    := ipc.io.bus.PWDATA
    for (core <- 0 until 4) {
      val intc = new J2Intc(IntcConfig(1))
      intc.io.bus <> io.intc(core)
      intc.io.requests(0) := ipc.io.interrupt(core)
      intc.io.nmi         := True
      intc.io.maskLevel   := 0
      intc.io.accept      := False
      io.candidate(core) <> intc.io.candidate
    }
  }
  case class Request(
      address: Int,
      write: Boolean = false,
      data: Long = 0,
      size: Int = 2,
      lock: Boolean = false
  )
  case class Reply(ready: Boolean, error: Boolean, data: Long)
  case class Commit(address: Int, write: Boolean, data: Long)
  class Rig(val dut: Probe) {
    val commits: ArrayBuffer[Commit] = mutable.ArrayBuffer.empty[Commit]
    dut.clockDomain.clockSim #= false
    for ((bus, i) <- dut.io.managers.zipWithIndex) {
      bus.address.HADDR     #= 0
      bus.address.HTRANS    #= 0
      bus.address.HWRITE    #= false
      bus.address.HSIZE     #= 2
      bus.address.HBURST    #= 0
      bus.address.HMASTER   #= i
      bus.address.HMASTLOCK #= false
      bus.address.HPROT     #= (if (i % 2 == 0) 10 else 3)
      bus.HWDATA            #= 0
    }
    for (bus <- dut.io.intc) {
      bus.PSEL    #= 0
      bus.PENABLE #= false
      bus.PWRITE  #= false
      bus.PADDR   #= 0
      bus.PWDATA  #= 0
      bus.PSTRB   #= 0
      bus.PPROT   #= 0
    }
    def edge(): Unit = {
      dut.clockDomain.clockSim #= true
      sleep(5)
      dut.clockDomain.clockSim #= false
      sleep(5)
    }
    def reset(): Unit = {
      for (bus <- dut.io.managers) {
        bus.address.HTRANS    #= 0
        bus.address.HMASTLOCK #= false
      }
      dut.clockDomain.assertReset()
      for (_ <- 0 until 4) edge()
      dut.clockDomain.deassertReset()
      sleep(1)
      commits.clear()
    }
    reset()
    def tick(): Seq[Reply] = {
      sleep(1)
      val result = dut.io.managers
        .map(b => Reply(b.HREADY.toBoolean, b.HRESP.toBoolean, b.HRDATA.toLong))
        .toSeq
      if (dut.io.commit.toBoolean) {
        commits += Commit(dut.io.address.toInt, dut.io.write.toBoolean, dut.io.data.toLong)
      }
      edge()
      result
    }
    def launch(requests: Seq[(Int, Request)]): Unit = {
      for ((i, req) <- requests) {
        val bus = dut.io.managers(i)
        bus.address.HADDR     #= req.address
        bus.address.HWRITE    #= req.write
        bus.address.HSIZE     #= req.size
        bus.address.HMASTLOCK #= req.lock
        bus.address.HTRANS    #= 2
        bus.HWDATA            #= 0xdeadbeefL
      }
      val replies = tick()
      for ((i, req) <- requests) {
        assert(replies(i).ready)
        dut.io.managers(i).address.HTRANS #= 0
        dut.io.managers(i).HWDATA         #= req.data
      }
    }
    def finish(ports: Seq[Int], failures: Set[Int] = Set.empty): Map[Int, Reply] = {
      val done   = mutable.Map.empty[Int, Reply]
      val errors = Array.fill(8)(0)
      var cycles = 0
      while (done.size != ports.size && cycles < 300) {
        val replies = tick()
        for (i <- ports if !done.contains(i)) {
          if (replies(i).error) errors(i) += 1
          if (replies(i).ready) {
            assertEquals(replies(i).error, failures(i))
            assertEquals(errors(i), if (failures(i)) 2 else 0)
            done(i) = replies(i)
          }
        }
        cycles += 1
      }
      assertEquals(done.keySet.toSet, ports.toSet, "bounded mailbox service failed")
      done.toMap
    }
    def single(port: Int, request: Request, fail: Boolean = false): Reply = {
      launch(Seq(port -> request))
      finish(Seq(port), if (fail) Set(port) else Set.empty)(port)
    }
    def write(port: Int, offset: Int, value: Long, size: Int = 2): Unit =
      single(port, Request(0x2000 + offset, write = true, data = value, size = size))
    def read(port: Int, offset: Int): Long = single(port, Request(0x2000 + offset)).data
    def intcWrite(core: Int, offset: Int, value: Long): Unit = {
      val bus = dut.io.intc(core)
      bus.PADDR   #= offset
      bus.PWRITE  #= true
      bus.PWDATA  #= value
      bus.PSTRB   #= 15
      bus.PSEL    #= 1
      bus.PENABLE #= false
      tick()
      bus.PENABLE #= true
      tick()
      bus.PSEL    #= 0
      bus.PENABLE #= false
      for (_ <- 0 until 3) tick()
    }
  }
  private lazy val compiled                = SimConfig.withVerilator.compile(new Probe)
  private def run(body: Rig => Unit): Unit = compiled.doSim(d => body(new Rig(d)))

  test("four concurrent producers, bus wait cycles, drop on overflow and remote consumers") {
    run { r =>
      val ports = Seq(1, 3, 5, 7)
      for (round <- 0 until 24; bank <- 0 until 4) {
        val offset = bank * 16
        val before = r.commits.size
        val requests = ports.map(i =>
          i -> Request(
            0x2008 + offset,
            write = true,
            data  = 0x80000000L | (round << 12) | (bank << 8) | i
          )
        )
        r.launch(requests)
        r.finish(ports)
        val writes = r.commits.drop(before).toSeq
        assertEquals(writes.size, 4, "each request must commit only once")
        assert(writes.forall(x => x.write && x.address == offset + 8))
        assertEquals(writes.map(_.data).toSet, requests.map(_._2.data).toSet)
        assertEquals(r.read(1, offset + 4), 0x41L)
        r.write(3, offset + 8, 0xdeadbeefL)
        assertEquals(r.read(1, offset + 4), 0x43L)
        assertEquals(r.read(1, offset + 8), writes.last.data)
        // Access is a software ownership convention, not an HMASTER filter.
        for ((word, consumer) <- writes.zip(ports.reverse))
          assertEquals(r.read(consumer, offset + 12), word.data)
        assertEquals(r.read(7, offset + 8), 0L)
        r.write(7, offset + 4, 3)
        assertEquals(r.read(1, offset + 4), 0L)
      }
    }
  }

  test("BE32 byte strobes, partial data ignored, and instruction ports cannot access APB") {
    run { r =>
      for (i <- Seq(0, 2, 4, 6)) r.single(i, Request(0x2008, write = true, data = 123), fail = true)
      assertEquals(r.commits.size, 0)
      r.write(1, 0, 0xffffffffL, size = 0) // MSB/RO depth field
      assertEquals(r.read(1, 0), 4L << 27)
      r.write(1, 3, 0x11, size = 0) // low byte: IE and watermark
      assertEquals(r.read(1, 0), (4L << 27) | 0x11)
      r.write(3, 8, 0xdeadbeefL, size = 1)
      r.write(5, 11, 0xab, size       = 0)
      assertEquals(r.read(7, 4), 0L)
      for (i <- 1 to 5) r.write(1, 8, i)
      assertEquals(r.read(1, 4), 0x43L)
      r.write(3, 4, 0x03000000, size = 0)
      assertEquals(r.read(1, 4), 0x43L)
      r.write(3, 7, 2, size = 0)
      assertEquals(r.read(1, 4), 0x41L)
    }
  }

  test("APB domain lock blocks mailbox peers while unrelated memory progresses") {
    run { r =>
      r.single(1, Request(0x2008, write = true, data = 11, lock = true))
      r.launch(Seq(3 -> Request(0x2008, write = true, data = 22), 4 -> Request(0)))
      r.finish(Seq(4))
      for (_ <- 0 until 12) {
        val replies = r.tick()
        assert(!replies(3).ready)
      }
      assertEquals(r.commits.count(_.write), 1)
      r.dut.io.managers(1).address.HMASTLOCK #= false
      r.finish(Seq(3))
      assertEquals(r.read(7, 12), 11L)
      assertEquals(r.read(7, 12), 22L)
    }
  }

  test("each bank drives its private INTC, masked arrival survives and ICPR does not clear IF") {
    run { r =>
      for (core <- 0 until 4) {
        r.intcWrite(core, IntcRegisters.priority, core + 1)
        r.intcWrite(core, IntcRegisters.setEnable, 1)
      }
      for (core <- 0 until 4) {
        val offset = core * 16
        r.write(1, offset + 8, 100 + core)
        assertEquals(r.dut.io.irq.toInt, 0)
        assert(r.dut.io.candidate.forall(!_.valid.toBoolean))
        r.write(1, offset, 1)
        for (_ <- 0 until 5) r.tick()
        for (i <- 0 until 4) {
          val c = r.dut.io.candidate(i)
          assertEquals(c.valid.toBoolean, i == core)
          if (i == core) {
            assertEquals(c.payload.vector.toInt, 64)
            assertEquals(c.payload.level.toInt, core + 1)
          }
        }
        r.intcWrite(core, IntcRegisters.clearPending, 1)
        assert(r.dut.io.candidate(core).valid.toBoolean)
        r.write(1, offset + 4, 1)
        assertEquals(r.read(1, offset + 4), 0x11L)
        assertEquals(r.read(core * 2 + 1, offset + 12), (100 + core).toLong)
        r.write(core * 2 + 1, offset + 4, 1)
        for (_ <- 0 until 5) r.tick()
        assertEquals(r.dut.io.irq.toInt, 0)
        assert(r.dut.io.candidate.forall(!_.valid.toBoolean))
      }
      for (core <- 0 until 4) r.write(1, core * 16 + 8, 0xc0 + core)
      r.reset()
      for (core <- 0 until 4) {
        assertEquals(r.read(1, core * 16 + 4), 0L)
        assertEquals(r.read(1, core * 16 + 12), 0L)
      }
      assertEquals(r.dut.io.irq.toInt, 0)
    }
  }
}
