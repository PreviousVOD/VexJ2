package j2.bus

import j2.bus.ahb5._
import j2.bus.apb._
import spinal.core._
import spinal.core.sim._
import spinal.lib._
import spinal.lib.bus.misc.SizeMapping
import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer
import scala.language.postfixOps

/** Bus-level qualification for four CPUs with independent I/D ports, not a four-CPU model. */
class J2BiuQuadSpec extends munit.FunSuite {
  private val managers  = 0 until 8
  private val dataPorts = Seq(1, 3, 5, 7)

  private val memoryBases = Seq(0x0000, 0x1000, 0x3000, 0x4000)

  class Probe(val managerCount: Int) extends Component {
    val io: Io = new Io
    class Io extends Bundle {
      val managers: Vec[Ahb5Master] = Vec(slave(Ahb5Master(J2Ahb.config)), managerCount)
      val memories: Vec[Ahb5]       = Vec(master(Ahb5(J2Ahb.config)), memoryBases.size)
      val peripherals: Vec[Apb4]    = Vec(master(Apb4(Apb4Config(32, 32))), 2)
      val apbAccepted: Bool         = out Bool ()
      val apbMaster: UInt           = out UInt (4 bits)
      val apbAddress: UInt          = out UInt (32 bits)
    }
    val matrix: Ahb5RoutingMatrix = new Ahb5RoutingMatrix(
      J2Ahb.config,
      managerCount,
      (memoryBases :+ 0x2000).map(base => SizeMapping(base, 0x1000)),
      (0 until managerCount).map { i =>
        if (i % 2 == 0) { Set(0, 1, 2, 3) }
        else { Set(0, 1, 2, 3, 4) }
      }
    )
    matrix.io.managers <> io.managers
    val bius: IndexedSeq[J2Biu] = (0 until 5).map { index =>
      val biu = new J2Biu(J2Ahb.config, managerCount)
      biu.setName(s"biu_$index")
      biu.io.managers <> matrix.io.destinations(index)
      biu
    }
    for (i <- memoryBases.indices)
      io.memories(i) <> bius(i).io.subordinate
    val bridge: Ahb5ToApb4Bridge = new Ahb5ToApb4Bridge(J2Ahb.config, wordInvariantBigEndian = true)
    bridge.io.ahb <> bius(4).io.subordinate
    val apb: Apb4Matrix = new Apb4Matrix(
      bridge.apbConfig,
      Seq(SizeMapping(0x2000, 0x400), SizeMapping(0x2800, 0x400))
    )
    apb.io.input <> bridge.io.apb
    io.peripherals <> apb.io.outputs
    io.apbAccepted := bridge.io.ahb.accepted
    io.apbMaster   := bridge.io.ahb.address.HMASTER
    io.apbAddress  := bridge.io.ahb.address.HADDR
  }

  case class Request(
      address: Int,
      write: Boolean = false,
      data: BigInt = 0,
      size: Int = 2,
      lock: Boolean = false
  )
  case class Reply(ready: Boolean, error: Boolean, data: BigInt)
  case class Beat(domain: Int, id: Int, request: Request, prot: Int)
  case class Pending(beat: Beat, var waits: Int, fail: Boolean, var errorFirst: Boolean = true)
  case class ApbBeat(address: Int, write: Boolean, data: BigInt, lanes: Int, prot: Int)

  /** Independent stateful slaves: effects occur at data completion, never at address acceptance. */
  class Rig(val dut: Probe) {
    private val managers                         = 0 until dut.managerCount
    val words: mutable.Map[Int, BigInt]          = mutable.Map.empty[Int, BigInt]
    val accepted: ArrayBuffer[Beat]              = mutable.ArrayBuffer.empty[Beat]
    val apbAccepted: ArrayBuffer[(Int, Int)]     = mutable.ArrayBuffer.empty[(Int, Int)]
    val effects: ArrayBuffer[(Int, BigInt, Int)] = mutable.ArrayBuffer.empty[(Int, BigInt, Int)]
    val pending: Array[Option[Pending]] = Array.fill[Option[Pending]](memoryBases.size)(None)
    private val apbPending              = Array.fill[Option[ApbBeat]](2)(None)
    private val apbWaits                = Array.fill(2)(0)
    private val held                    = Array.fill[Option[BigInt]](memoryBases.size)(None)
    var latency: Int => Int             = _ => 3
    var failing: Int => Boolean         = _ => false
    var cycles: Int                     = 0

    def read(address: Int): BigInt =
      words.getOrElse(address & ~3, BigInt(0x5a000000L | (address & ~3)))
    def lanes(request: Request): Int = ((1 << (1 << request.size)) - 1) <<
      (4 - (1 << request.size) - (request.address & 3))
    def store(address: Int, data: BigInt, strobe: Int): Unit = {
      val mask = (0 until 4)
        .filter(i => (strobe & (1 << i)) != 0)
        .foldLeft(BigInt(0))((m, i) => m | (BigInt(255) << (8 * i)))
      words(address & ~3) = (read(address) & (BigInt("ffffffff", 16) ^ mask)) | (data & mask)
      effects += ((address & ~3, data, strobe))
    }
    def edge(): Unit = {
      dut.clockDomain.clockSim #= true
      sleep(5)
      dut.clockDomain.clockSim #= false
      sleep(5)
    }
    def idle(port: Int, lock: Boolean = false): Unit = {
      dut.io.managers(port).address.HTRANS    #= 0
      dut.io.managers(port).address.HMASTLOCK #= lock
    }
    def address(port: Int, r: Request): Unit = {
      val bus = dut.io.managers(port)
      bus.address.HADDR     #= r.address
      bus.address.HWRITE    #= r.write
      bus.address.HSIZE     #= r.size
      bus.address.HMASTLOCK #= r.lock
      bus.address.HTRANS    #= 2
    }
    def reset(): Unit = {
      for (i <- managers) {
        val bus = dut.io.managers(i)
        address(i, Request(0))
        idle(i)
        bus.address.HBURST  #= 0
        bus.address.HMASTER #= i
        bus.address.HPROT   #= (if (i % 2 == 0) 10 else 3)
        bus.HWDATA          #= 0
      }
      for (bus <- dut.io.memories) {
        bus.HREADYOUT #= true
        bus.HRESP     #= false
        bus.HRDATA    #= 0
      }
      for (bus <- dut.io.peripherals) {
        bus.PREADY  #= false
        bus.PSLVERR #= false
        bus.PRDATA  #= 0
      }
      dut.clockDomain.assertReset()
      for (_ <- 0 until 4)
        edge()
      for (i <- memoryBases.indices) {
        pending(i) = None
        held(i)    = None
      }
      for (i <- 0 until 2) {
        apbPending(i) = None
        apbWaits(i)   = 0
      }
      dut.clockDomain.deassertReset()
      sleep(1)
    }
    dut.clockDomain.clockSim #= false
    reset()

    def tick(): Seq[Reply] = {
      for ((bus, i) <- dut.io.memories.zipWithIndex) {
        val p = pending(i)
        bus.HREADYOUT #= p.forall(x => x.waits == 0 && (!x.fail || !x.errorFirst))
        bus.HRESP     #= p.exists(x => x.waits == 0 && x.fail)
        bus.HRDATA    #= p.map(x => read(x.beat.request.address)).getOrElse(BigInt(0))
      }
      sleep(1)
      for ((bus, i) <- dut.io.peripherals.zipWithIndex) {
        val selected = bus.PSEL.toInt != 0
        val access   = selected && bus.PENABLE.toBoolean
        val beat = ApbBeat(
          bus.PADDR.toBigInt.toInt,
          bus.PWRITE.toBoolean,
          bus.PWDATA.toBigInt,
          bus.PSTRB.toInt,
          bus.PPROT.toInt
        )
        if (selected) {
          if (!access) {
            assert(apbPending(i).isEmpty, "duplicate APB SETUP")
            apbPending(i) = Some(beat)
            apbWaits(i)   = latency(beat.address)
          } else {
            assertEquals(apbPending(i), Some(beat), "APB payload changed during wait")
          }
        } else {
          assert(apbPending(i).isEmpty, "APB transfer disappeared")
        }
        bus.PREADY #= (access && apbWaits(i) == 0)
        // Poison ERROR outside completion, as permitted by APB.
        bus.PSLVERR #= (!access || apbWaits(i) != 0 || failing(beat.address))
        bus.PRDATA  #= (if (selected) read(beat.address) else BigInt(0))
      }
      sleep(1)
      val replies = dut.io.managers
        .map(b => Reply(b.HREADY.toBoolean, b.HRESP.toBoolean, b.HRDATA.toBigInt))
        .toSeq
      if (dut.io.apbAccepted.toBoolean) {
        apbAccepted += ((dut.io.apbMaster.toInt, dut.io.apbAddress.toBigInt.toInt))
      }
      for ((bus, i) <- dut.io.memories.zipWithIndex) {
        val a = bus.address
        val signature = a.HADDR.toBigInt | (a.HTRANS.toBigInt << 32) |
          (a.HBURST.toBigInt << 34) | (a.HSIZE.toBigInt << 37) |
          (a.HMASTER.toBigInt << 40) | (a.HPROT.toBigInt << 44) |
          (BigInt(if (a.HWRITE.toBoolean) 1 else 0) << 48) |
          (BigInt(if (a.HMASTLOCK.toBoolean) 1 else 0) << 49) |
          (bus.HWDATA.toBigInt << 50)
        if (!bus.HRESP.toBoolean) {
          held(i).foreach(old => assertEquals(signature, old, "AHB address changed during wait"))
        }
        held(i) = if (!bus.HREADY.toBoolean && !bus.HRESP.toBoolean) Some(signature) else None
        pending(i).foreach { p =>
          if (p.waits > 0) {
            p.waits -= 1
          } else if (p.fail && p.errorFirst) {
            p.errorFirst = false
          } else {
            if (p.beat.request.write && !p.fail) {
              store(p.beat.request.address, bus.HWDATA.toBigInt, lanes(p.beat.request))
            }
            pending(i) = None
          }
        }
        if (bus.HSEL.toBoolean && bus.HREADY.toBoolean && bus.address.HTRANS.toInt >= 2) {
          assert(pending(i).isEmpty, "overlapping AHB data phases")
          val a = bus.address
          val beat = Beat(
            i,
            a.HMASTER.toInt,
            Request(
              a.HADDR.toBigInt.toInt,
              a.HWRITE.toBoolean,
              size = a.HSIZE.toInt,
              lock = a.HMASTLOCK.toBoolean
            ),
            a.HPROT.toInt
          )
          accepted += beat
          pending(i) = Some(
            Pending(beat, latency(beat.request.address), failing(beat.request.address))
          )
        }
      }
      for (
        (bus, i) <- dut.io.peripherals.zipWithIndex if bus.PSEL.toInt != 0 && bus.PENABLE.toBoolean
      )
        if (bus.PREADY.toBoolean) {
          val beat = apbPending(i).get
          assertEquals(beat.prot, 1, "D-port privilege/instruction attributes changed")
          if (beat.write && !bus.PSLVERR.toBoolean) {
            store(beat.address, beat.data, beat.lanes)
          }
          apbPending(i) = None
        } else {
          apbWaits(i) -= 1
        }
      edge()
      cycles += 1
      assert(cycles < 100000, "global test timeout")
      replies
    }

    def launch(requests: Seq[(Int, Request)]): Unit = {
      for ((i, r) <- requests) {
        address(i, r)
        dut.io.managers(i).HWDATA #= 0xdeadbeefL // Not this transfer's write data.
      }
      val reply = tick()
      for ((i, r) <- requests) {
        assert(reply(i).ready, s"manager $i not idle before launch")
        idle(i, r.lock)
        dut.io.managers(i).HWDATA #= r.data
      }
    }
    def finish(ports: Seq[Int], failures: Set[Int] = Set.empty): Map[Int, Reply] = {
      val done   = mutable.Map.empty[Int, Reply]
      val errors = Array.fill(dut.managerCount)(0)
      var waited = 0
      while (done.size != ports.size && waited < 800) {
        val replies = tick()
        for (i <- ports if !done.contains(i)) {
          if (replies(i).error) {
            errors(i) += 1
          }
          if (replies(i).ready) {
            assertEquals(replies(i).error, failures(i), s"manager $i error response")
            assertEquals(errors(i), if (failures(i)) 2 else 0, s"manager $i ERROR cycle count")
            done(i) = replies(i)
          }
        }
        waited += 1
      }
      assertEquals(done.keySet.toSet, ports.toSet, "bounded service/progress failed")
      done.toMap
    }
    def single(port: Int, r: Request, fail: Boolean = false): Reply = {
      launch(Seq(port -> r))
      finish(Seq(port), if (fail) Set(port) else Set.empty)(port)
    }
  }

  private lazy val compiled                = SimConfig.withVerilator.compile(new Probe(8))
  private lazy val singleCoreCompiled      = SimConfig.withVerilator.compile(new Probe(2))
  private def run(body: Rig => Unit): Unit = compiled.doSim(dut => body(new Rig(dut)))

  for (count <- Seq(2, 8))
    test(
      s"$count managers: waited XIP/DDR instruction reads do not delay other memory data reads"
    ) {
      val model = if (count == 2) { singleCoreCompiled }
      else { compiled }
      model.doSim { dut =>
        val r = new Rig(dut)
        for (slow <- Seq(0x3000, 0x4000); fast <- memoryBases.filter(_ != slow)) {
          r.latency = _ => 2
          val start = r.cycles
          r.single(1, Request(fast + 0x80))
          val baseline = r.cycles - start
          r.latency = address =>
            if ((address & 0xf000) == slow) { 200 }
            else { 2 }
          val concurrentStart = r.cycles
          r.launch(Seq(0 -> Request(slow + 0x80), 1 -> Request(fast + 0x80)))
          var done = false
          while (!done && r.cycles - concurrentStart < 50) {
            val replies = r.tick()
            assert(!replies(0).ready, "slow instruction transaction finished too early")
            done = replies(1).ready
            if (done) {
              assertEquals(replies(1).data, r.read(fast + 0x80))
              assert(!replies(1).error)
            }
          }
          assert(done, "unrelated memory stalled behind instruction fetch")
          assertEquals(r.cycles - concurrentStart, baseline, "unrelated wait added D-bus latency")
          assertEquals(r.finish(Seq(0))(0).data, r.read(slow + 0x80))
          println(
            s"BIU independence managers=$count slow=$slow fast=$fast D-latency=$baseline cycles"
          )
        }
      }
    }

  test(
    "eight IDs preserve simultaneous request, write-data and response ownership under random waits"
  ) {
    run { r =>
      val random = new scala.util.Random(0x42495538)
      r.latency = _ => random.nextInt(9)
      for (round <- 0 until 48) {
        val requests = managers.map { i =>
          val bases = if (i % 2 == 0) { memoryBases }
          else { memoryBases :+ 0x2000 }
          val address = bases(random.nextInt(bases.size)) + i * 32 + (round % 4) * 4
          i -> Request(
            address,
            write = i % 2 == 1 && random.nextBoolean(),
            data  = BigInt(32, random)
          )
        }
        val expected     = requests.map { case (i, req) => i -> r.read(req.address) }.toMap
        val before       = r.accepted.size
        val apbBefore    = r.apbAccepted.size
        val writesBefore = r.effects.size
        r.launch(requests)
        val done = r.finish(managers)
        for ((i, req) <- requests)
          if (!req.write) {
            assertEquals(done(i).data, expected(i))
          }
        val native = r.accepted.drop(before)
        assertEquals(
          native.map(b => (b.id, b.request.address)).toSet,
          requests
            .filter(r => (r._2.address & 0xf000) != 0x2000)
            .map { case (i, req) => (i, req.address) }
            .toSet
        )
        assert(native.forall(b => b.prot == (if (b.id % 2 == 0) 10 else 3)))
        assertEquals(
          r.apbAccepted.drop(apbBefore).toSet,
          requests
            .filter(r => (r._2.address & 0xf000) == 0x2000)
            .map { case (i, req) => (i, req.address) }
            .toSet
        )
        assertEquals(
          r.effects.drop(writesBefore).toSeq.sorted,
          requests.collect { case (_, req) if req.write => (req.address, req.data, 15) }.sorted
        )
        assertEquals(native.size + r.apbAccepted.size - apbBefore, 8, "duplicate/missing transfer")
      }
    }
  }

  test("round-robin service stays bounded with all eight ports continuously requeued") {
    run { r =>
      r.latency = _ => 4
      val counts = Array.fill(8)(0)
      val last   = Array.fill(8)(0)
      val target = 16
      r.launch(managers.map(i => i -> Request(0x100 + i * 4)))
      var launching = Set.empty[Int]
      while (counts.exists(_ < target)) {
        val replies = r.tick()
        val next    = mutable.Set.empty[Int]
        for (i <- managers if counts(i) < target)
          if (launching(i)) {
            assert(replies(i).ready)
            r.idle(i)
          } else if (replies(i).ready) {
            assert(!replies(i).error)
            assertEquals(replies(i).data, r.read(0x100 + i * 4))
            assert(r.cycles - last(i) < 256, s"manager $i starved")
            last(i) = r.cycles
            counts(i) += 1
            if (counts(i) < target) {
              r.address(i, Request(0x100 + i * 4))
              next += i
            }
          }
        launching = next.toSet
        assert(r.cycles < 4000, "saturated arbitration timed out")
      }
      assertEquals(r.accepted.size, 8 * target)
      for (i <- managers)
        assertEquals(r.accepted.count(_.id == i), target)
    }
  }

  test("each D port reserves each whole BIU through gaps while another domain progresses") {
    run { r =>
      for (base <- memoryBases :+ 0x2000; owner <- dataPorts) {
        val other = if (base == 0) { 0x1000 }
        else { 0 }
        // The owner's I port has no authority to borrow or release its D-port lock.
        val competitors = dataPorts.filter(_ != owner) ++
          (if (base != 0x2000) Seq(owner - 1) else Seq.empty)
        val read = r.single(owner, Request(base + 0x100, lock = true)).data
        // Distinct APB peripherals still share one reservation.
        val contested = base + (if (base == 0x2000) 0x800 else 0x200)
        r.launch(competitors.map(i => i -> Request(contested + i * 4)))
        for (_ <- 0 until 12) {
          val replies = r.tick()
          assert(competitors.forall(i => !replies(i).ready))
        }
        assertEquals(r.single((owner + 1) % 8, Request(other + 0x80)).data, r.read(other + 0x80))
        r.single(owner, Request(base + 0x100, write = true, data = read | 0x80, lock = true))
        for (_ <- 0 until 8) {
          val replies = r.tick()
          assert(competitors.forall(i => !replies(i).ready))
        }
        r.idle(owner) // Release requires no dummy memory transfer.
        r.finish(competitors)
      }
    }
  }

  test("leading locked IDLE and a stalled unlock retain ownership through completion and ERROR") {
    run { r =>
      for (fail <- Seq(false, true)) {
        r.address(7, Request(0x80, lock = true))
        r.idle(7, lock = true)
        for (_ <- 0 until 8)
          r.tick()
        r.launch(Seq(1 -> Request(0x84)))
        for (_ <- 0 until 12)
          assert(!r.tick()(1).ready)
        r.latency = _ => 20
        r.failing = a => fail && a == 0x80
        r.launch(Seq(7 -> Request(0x80, write = true, data = 0xcafebabeL, lock = true)))
        r.idle(7) // HMASTLOCK low is not sampled until upstream HREADY.
        val before = r.accepted.count(_.id == 1)
        var done   = false
        var errors = 0
        for (_ <- 0 until 100 if !done) {
          val replies = r.tick()
          assertEquals(r.accepted.count(_.id == 1), before)
          assert(!replies(1).ready)
          if (replies(7).error) {
            errors += 1
          }
          done = replies(7).ready
        }
        assert(done)
        assertEquals(errors, if (fail) 2 else 0)
        r.finish(Seq(1))
      }
    }
  }

  test("four competing TAS-style byte RMW sequences exclude interleaving on every byte lane") {
    run { r =>
      for (domain <- 0 until 3; offset <- 0 until 4) {
        val address = domain * 0x1000 + 0x100 + offset
        val shift   = (3 - offset) * 8
        val mask    = BigInt(255) << shift
        val initial = BigInt("11223344", 16) & (BigInt("ffffffff", 16) ^ mask)
        r.words(address & ~3) = initial
        r.launch(dataPorts.map(i => i -> Request(address, size = 0, lock = true)))
        val waiting = mutable.Set.from(dataPorts)
        var wins    = 0
        while (waiting.nonEmpty) {
          var winner = Option.empty[(Int, BigInt)]
          var cycles = 0
          while (winner.isEmpty && cycles < 200) {
            val replies = r.tick()
            val ready   = waiting.filter(i => replies(i).ready).toSeq
            assert(ready.size <= 1, "two RMW owners acquired the same domain")
            winner = ready.headOption.map(i => i -> replies(i).data)
            cycles += 1
          }
          assert(winner.nonEmpty, "locked contender made no progress")
          val (port, word) = winner.get
          if (((word >> shift) & 255) == 0) {
            wins += 1
          }
          for (_ <- 0 until 5) {
            val replies = r.tick()
            assert(waiting.filter(_ != port).forall(i => !replies(i).ready))
          }
          r.single(
            port,
            Request(
              address,
              write = true,
              data  = word | (BigInt(128) << shift),
              size  = 0,
              lock  = true
            )
          )
          r.idle(port)
          waiting -= port
        }
        assertEquals(wins, 1)
        assertEquals(r.read(address), initial | (BigInt(128) << shift), "neighboring bytes changed")
        r.tick() // Sample the final unlocked IDLE before starting a new lock domain.
      }
    }
  }

  test(
    "eight-port errors preserve ownership and cannot leak forbidden instruction accesses onto APB"
  ) {
    run { r =>
      r.failing = a => a == 0x100 || a == 0x2100
      val requests = Seq(
        0 -> Request(0x2100),
        1 -> Request(0x2100, write = true, data = 11),
        2 -> Request(0x100),
        3 -> Request(0x2400),
        4 -> Request(0x9000),
        5 -> Request(0x1100, write = true, data = 55),
        6 -> Request(0x1104),
        7 -> Request(0x2101, write = true, size = 1)
      )
      r.launch(requests)
      val replies = r.finish(managers, Set(0, 1, 2, 3, 4, 7))
      assertEquals(replies(6).data, r.read(0x1104))
      assertEquals(r.effects.toSeq, Seq((0x1100, BigInt(55), 15)))
      assert(r.apbAccepted.forall(_._1 % 2 == 1))
      r.failing = _ => false
      r.single(7, Request(0x2100, lock = true))
      r.failing = _ == 0x2100
      r.single(7, Request(0x2100, lock = true), fail = true)
      r.launch(Seq(1 -> Request(0x2800)))
      for (_ <- 0 until 12)
        assert(!r.tick()(1).ready, "ERROR silently released a retained lock")
      r.idle(7)
      r.finish(Seq(1))
    }
  }

  test(
    "system reset cancels waited writes and reservations in all domains without stale responses"
  ) {
    run { r =>
      r.single(7, Request(0x100, lock = true))
      r.latency = _ => 100
      r.launch(
        Seq(
          0 -> Request(0x104),
          1 -> Request(0x1100, write = true, data = 1),
          3 -> Request(0x2100, write = true, data = 3, lock = true),
          5 -> Request(0x2800, write = true, data = 5)
        )
      )
      for (_ <- 0 until 20)
        r.tick()
      assert(r.pending(1).nonEmpty)
      assert(r.dut.io.peripherals(0).PENABLE.toBoolean)
      assert(r.effects.isEmpty)
      r.reset() // Reset managers, fabric and modeled slaves together.
      r.latency = _ => 2
      val requests = managers.map(i => i -> Request((i % 2) * 0x1000 + 0x200 + i * 4))
      r.launch(requests)
      val replies = r.finish(managers)
      requests.foreach { case (i, req) => assertEquals(replies(i).data, r.read(req.address)) }
      r.single(1, Request(0x2800, write = true, data = 0x12345678))
      assertEquals(r.effects.toSeq, Seq((0x2800, BigInt(0x12345678), 15)))
    }
  }
}
