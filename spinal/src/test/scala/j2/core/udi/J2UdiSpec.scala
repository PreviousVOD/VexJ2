package j2.core.udi

import j2.core._
import j2.bus._
import spinal.core._
import spinal.core.sim._
import spinal.lib._
import scala.collection.mutable
import scala.concurrent.duration._
import spinal.lib.bus.wishbone.Wishbone
import scala.language.postfixOps

class J2UdiSpec extends munit.FunSuite {
  override val munitTimeout: FiniteDuration = 2.minutes

  private val testIdcode = 0xb4a3200fL

  class Probe extends Component {
    val io: Io = new Io
    class Io extends Bundle {
      val littleEndian: Bool     = in Bool ()
      val event: Stream[J2Event] = slave(Stream(new J2Event))
      val pins: J2UdiPins        = slave(J2UdiPins())
      val ibus: Wishbone         = master(J2Wishbone())
      val dbus: Wishbone         = master(J2Wishbone())
      val mode: Bool             = out Bool ()
      val hold: Bool             = out Bool ()
      val pc: UInt               = out UInt (32 bits)
      val savedPc: UInt          = out UInt (32 bits)
      val savedSp: UInt          = out UInt (32 bits)
    }
    val cpu: J2Core = new J2Core(
      J2CoreConfig(udiEnabled = true, udiIdcode = testIdcode, eventInjection = true)
    )
    cpu.io.littleEndian := io.littleEndian
    cpu.io.resetRequest := False; cpu.io.resetVector := 0
    cpu.io.interrupts   := 0; cpu.io.nmi             := True
    cpu.io.event <> io.event
    cpu.io.udi <> io.pins
    io.pc      := cpu.io.pc
    io.mode    := cpu.io.aseMode; io.hold  := cpu.io.aseHold
    io.savedPc := cpu.io.asePc; io.savedSp := cpu.io.aseSp
    val ib: J2AhbToWishbone = new J2AhbToWishbone
    val db: J2AhbToWishbone = new J2AhbToWishbone
    J2Ahb.connect(cpu.io.ibus, ib.io.ahb); J2Ahb.connect(cpu.io.dbus, db.io.ahb)
    io.ibus <> ib.io.wb; io.dbus <> db.io.wb
  }
  private lazy val compiled = SimConfig.withVerilator.compile(new Probe)
  for ((order, little) <- Seq("big" -> false, "little" -> true))
    test(s"$order-endian JTAG upload, context capture and resume")(exerciseMonitor(order, little))

  private def exerciseMonitor(order: String, little: Boolean): Unit = {
    val out = if (little) "../build/little/ase" else "../build/ase"
    val build =
      new ProcessBuilder("make", "-C", "../sw/ase", s"J2_ENDIAN=$order").inheritIO().start()
    assertEquals(build.waitFor(), 0)
    val bytes =
      java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(s"$out/monitor.bin"))
    val image = bytes.grouped(4).map(b => b.foldLeft(0L)((v, x) => (v << 8) | (x & 255))).toVector
    compiled.doSim(name = order) { dut =>
      dut.io.littleEndian #= little
      def busWord(value: Long): Long =
        if (little) Integer.reverseBytes(value.toInt).toLong & 0xffffffffL else value
      def opcode(value: Int): Int =
        if (little) ((value & 255) << 8) | (value >> 8) else value
      val memory = mutable.Map[Long, Long](0L -> 0x100L, 4L -> 0x900L, 0x140L -> 0x400L)
      val code = mutable.Map[Long, Int](
        0x100L -> 0xd10f,
        0x102L -> 0xe02a, // pointer, r0=42
        0x104L -> 0x7001,
        0x106L -> 0x2102, // increment, store counter
        0x108L -> 0x11f1, // store application SP
        0x10aL -> 0xaffb,
        0x10cL -> 9
      ) // branch + delay slot
      memory(0xc0L) = 0x600L; memory(0x640L) = 0x480L
      code ++= Seq(
        0x600L -> 0x2f06,
        0x602L -> 0x2f16,
        0x604L -> 0xd10e,
        0x606L -> 0xe055,
        0x608L -> 0x2102,
        0x60aL -> 0x61f6,
        0x60cL -> 0x60f6,
        0x60eL -> 0x002b,
        0x610L -> 9
      )
      dut.io.event.valid           #= false
      dut.io.event.payload.command #= 0; dut.io.event.payload.vector      #= 0x30
      dut.io.event.payload.level   #= 15; dut.io.event.payload.bypassMask #= true
      var acceptedEvents = 0
      val pins           = dut.io.pins
      pins.tck #= false; pins.tms #= true; pins.tdi #= false; pins.trstN #= false
      for (b <- Seq(dut.io.ibus, dut.io.dbus)) { b.ACK #= false; b.ERR #= false; b.DAT_MISO #= 0 }
      dut.clockDomain.clockSim #= false
      val waits = Array(0, 0)
      var failingFetches = Set.empty[Long]
      var addressErrorVectors = 0
      def cycles(n: Int): Unit = for (_ <- 0 until n) {
        for ((b, port) <- Seq(dut.io.ibus, dut.io.dbus).zipWithIndex) {
          b.ACK #= false
          b.ERR #= false
          if (b.CYC.toBoolean && b.STB.toBoolean) {
            val address = b.ADR.toLong
            assert((address & 0xf0000000L) != 0xe0000000L, "private transfer escaped")
            if (waits(port) == 3) {
              val failed = port == 0 && failingFetches.contains(address)
              b.ACK #= !failed
              b.ERR #= failed
              waits(port) = 0
              if (failed) failingFetches -= address
              if (port == 1 && !b.WE.toBoolean && address == 0x24L) addressErrorVectors += 1
              if (port == 0)
                b.DAT_MISO #= ((opcode(code.getOrElse(address, 9)).toLong << 16) | opcode(
                  code.getOrElse(address + 2, 9)
                ))
              else {
                if (b.WE.toBoolean) memory(address) = busWord(b.DAT_MOSI.toLong)
                b.DAT_MISO #= busWord(memory.getOrElse(address, 0L))
              }
            } else waits(port) += 1
          }
        }
        sleep(2)
        val acceptEvent = dut.io.event.valid.toBoolean && dut.io.event.ready.toBoolean
        dut.clockDomain.clockSim #= true; sleep(5)
        if (acceptEvent) { acceptedEvents += 1; dut.io.event.valid #= false }
        dut.clockDomain.clockSim #= false; sleep(3)
      }
      dut.clockDomain.assertReset(); cycles(4); dut.clockDomain.deassertReset(); cycles(30)
      pins.trstN #= true; cycles(20)
      val random = new scala.util.Random(724)
      def tick(tms: Boolean, tdi: Boolean = false): Boolean = {
        pins.tck #= false; pins.tms #= tms; pins.tdi #= tdi; cycles(8 + random.nextInt(6))
        val out = pins.tdo.toBoolean
        pins.tck #= true; cycles(8 + random.nextInt(6))
        pins.tck #= false; cycles(8 + random.nextInt(6))
        out
      }
      for (_ <- 0 until 6) tick(true)
      tick(false)
      def scan(ir: Boolean, value: Long, bits: Int): Long = {
        tick(true)
        if (ir) tick(true)
        tick(false); tick(false)
        var out = 0L
        for (i <- 0 until bits) if (tick(i == bits - 1, ((value >>> i) & 1) != 0)) out |= 1L << i
        tick(true); tick(false)
        out
      }
      def command(n: Int): Unit = { scan(true, n, 4); () }
      def status(): Long        = { command(2); scan(false, 0, 32) }
      def exchange(value: Long): Long = {
        var polls = 0
        while ((scan(false, 0, 3) & 1) == 0 && polls < 200) polls += 1
        if (polls == 200)
          println(
            s"UDI status=${status().toHexString} savedPc=${dut.io.savedPc.toLong.toHexString}"
          )
        assert(
          polls < 200,
          s"SDDR timeout pc=${dut.io.pc.toLong.toHexString} mode=${dut.io.mode.toBoolean} hold=${dut.io.hold.toBoolean}"
        )
        scan(false, value, 32)
      }
      assertEquals(scan(false, 0xffffffffL, 32), testIdcode, "IDCODE after TMS reset")
      assertEquals(scan(false, 0, 32), testIdcode, "Capture-DR reloads the configured value")
      assertEquals(scan(true, 0x7eff, 16), 0xeffdL)
      cycles(100)
      command(15)
      assertEquals(scan(false, 11, 4), 6L, "one-bit BYPASS")
      command(5); scan(false, 0x1000, 32) // Outside 4 KiB.
      assert((status() & 0x10) != 0)
      command(5); exchange((image.size - 1) * 4); exchange(image.head)
      pins.trstN #= false; cycles(20); pins.trstN #= true; cycles(20)
      for (_ <- 0 until 6) tick(true)
      tick(false)
      assertEquals(status() & 0x21, 0L, "TAP reset aborts a partial image")
      command(5)
      scan(false, (image.size - 1) * 4, 32)
      // The descriptor exception ends here. Even a full-length ready poll must
      // leave the first payload word for the following SDDR scan.
      assertEquals(scan(false, 0xdeadbeefL, 32), 0x4a320001L)
      scan(false, image.head, 32)
      for (word <- image.tail) exchange(word)
      assertEquals(status() & 0x33, 3L, "complete image valid while core held")
      pins.trstN #= false; cycles(20); pins.trstN #= true; cycles(20)
      tick(false)
      assertEquals(scan(false, 0, 32), testIdcode, "nTRST selects IDCODE while the CPU is held")
      assertEquals(status() & 0x33, 3L, "TAP reset retains a completed image")
      command(8); scan(true, 0x6e, 8) // Full TI form, eight shifted bits.
      cycles(2000)
      assertEquals(scan(false, 0, 3) & 1L, 1L, "monitor reply ready before IDCODE scans")
      assertEquals(scan(true, 0xeffd, 16), 0xeffdL)
      assertEquals(scan(false, 7, 3), testIdcode & 7)
      assertEquals(scan(false, 0xdeadbeefL, 32), testIdcode)
      command(14)
      assertEquals(scan(false, 0, 32), testIdcode, "short SDIR selects IDCODE")
      scan(true, 0x6e, 8)
      assertEquals(exchange(0), 0x42524b0cL, "ID scans preserve the pending monitor reply")
      assert(dut.io.mode.toBoolean)
      assertEquals(dut.io.savedPc.toLong, 0x100L)
      assertEquals(dut.io.savedSp.toLong, 0x900L)
      exchange(0x03080000) // EXEC SEQUENCE: load the input, add one, store the result
      for (op <- Seq(0x6042, 0x7001, 0x2506)) exchange(op.toLong << 16)
      exchange(0x12345678)
      assertEquals(exchange(0), 0x12345679L)
      def writeWord(address: Long, value: Long): Unit = {
        exchange(0x02010000); exchange(address);
        exchange(value)
      }
      def readWord(address: Long): Long = {
        exchange(0x02020000); exchange(address)
        exchange(0)
      }
      // The application runs out of ordinary instruction memory. BAR4 deliberately
      // watches the UBC vector's monitor handler while BAR3 watches application code.
      val hbc = 0xe0000200L
      writeWord(hbc + 0x30, 0x104)
      writeWord(hbc + 0x40, busWord(image(0x24 / 4)))
      writeWord(hbc + 0xcc, 0x18)
      writeWord(hbc + 0xf0, 0)
      exchange(9L << 16)
      assertEquals(exchange(0), 0x42524b04L)
      assert(dut.io.mode.toBoolean)
      assertEquals(dut.io.savedPc.toLong, 0x104L)
      assertEquals(readWord(0xe0010040L), 42L, "ADD has not executed")
      assertEquals(readWord(hbc + 0xf0), 0x4000L, "only the application PC matched")
      // Move BAR3 to the branch's delay slot. Resume through ADD and the store.
      code(0x10cL) = 0x7002 // ADD #2,R0 in the delay slot.
      writeWord(hbc + 0x30, 0x10c)
      writeWord(hbc + 0xf0, 0)
      exchange(9L << 16)
      assertEquals(exchange(0), 0x42524b04L)
      assertEquals(dut.io.savedPc.toLong, 0x104L, "resume at the branch destination")
      assertEquals(memory.get(0x400L), Some(43L))
      assertEquals(readWord(0xe0010040L), 45L, "the delay slot committed exactly once")
      code(0x10cL) = 9
      assertEquals(readWord(hbc + 0xf0), 0x4000L)
      // Channel 0 observes the next longword store in architectural operand order.
      writeWord(hbc, 0x400)
      writeWord(hbc + 8, 46)
      writeWord(hbc + 0xa0, 0x106b)
      writeWord(hbc + 0x30, 0x10a) // stop at the branch after the store
      writeWord(hbc + 0xcc, 9)
      writeWord(hbc + 0xf0, 0)
      exchange(9L << 16)
      assertEquals(exchange(0), 0x42524b04L)
      assertEquals(memory(0x400L), 46L)
      assertEquals(readWord(hbc + 0xf0) & 0x20L, 0x20L)
      writeWord(hbc + 0xcc, 0)
      exchange(0) // Request GET VERSION after the register write.
      assertEquals(exchange(9L << 16), 0x54471020L)
      cycles(2000)
      assert(!dut.io.mode.toBoolean)
      assert(memory.getOrElse(0x400L, 0L) > 42)
      assertEquals(memory.get(0x404L), Some(0x900L))
      for (iteration <- 0 until 12) {
        command(15); command(12)
        assertEquals(exchange(0), 0x42524b0cL)
        val stopped = memory(0x400L)
        if (iteration == 0) dut.io.event.valid #= true
        cycles(1000); assertEquals(memory(0x400L), stopped)
        if (iteration == 0)
          assertEquals(acceptedEvents, 0, "ASE must not acknowledge an application interrupt")
        command(5) // Upload is rejected during monitor execution.
        assert((status() & 0x15) == 0x15)
        command(12)
        // Reissuing the same instruction must not create a later second break.
        command(12)
        assertEquals(exchange(9L << 16), 0x54471020L)
        cycles(2000)
        assert(!dut.io.mode.toBoolean)
        assert(
          memory(0x400L) > stopped,
          s"counter ${memory(0x400L)} <= $stopped pc=${dut.io.pc.toLong.toHexString} saved=${dut.io.savedPc.toLong.toHexString} sp=${memory(0x404L).toHexString}"
        )
        assertEquals(memory(0x404L), 0x900L)
        if (iteration == 0) {
          assertEquals(acceptedEvents, 1)
          assertEquals(memory.get(0x480L), Some(0x55L))
        }
      }
      // Boot again without a re-upload, then break a sleeping application.
      command(7); cycles(100)
      code(0x104L) = 0x001b; code(0x106L) = 0x7001; code(0x108L) = 0x2102
      command(8); command(6)
      assertEquals(exchange(0), 0x42524b0cL)
      writeWord(hbc + 0x30, 0x106)
      writeWord(hbc + 0xcc, 0x08)
      exchange(9L << 16)
      cycles(1000)
      assert(!dut.io.mode.toBoolean, "prefetch beyond SLEEP is not an executed PC")
      command(15); command(12)
      assertEquals(exchange(0), 0x42524b0cL)
      assertEquals(
        dut.io.savedPc.toLong,
        0x106L,
        "BREAK wakes SLEEP after the sleeping instruction"
      )
      writeWord(hbc + 0xcc, 0)
      exchange(0)
      assertEquals(exchange(9L << 16), 0x54471020L)
      cycles(1000)
      assertEquals(memory(0x400L), 43L)
      // Exercise every saved register with nonzero state, including SR and MAC results.
      command(7); cycles(100); code.clear()
      var pc                  = 0x100L
      var literal             = 0x300L
      def emit(op: Int): Unit = { code(pc) = op; pc += 2 }
      def load(reg: Int, value: Long): Unit = {
        emit(0xd000 | (reg << 8) | ((literal - ((pc + 4) & ~3L)) / 4).toInt)
        memory(literal) = value; literal += 4
      }
      load(1, 0x400)
      for (r <- 2 to 14) emit(0xe000 | (r << 8) | (0x20 + r))
      val special = Seq(
        (0x401e, 0x0012, 0x12345678L),
        (0x402e, 0x0022, 0x2000L),
        (0x402a, 0x002a, 0xabcdef00L),
        (0x400a, 0x000a, 0x10111213L),
        (0x401a, 0x001a, 0x21222324L),
        (0x400e, 0x0002, 0x301L)
      )
      for ((write, _, value) <- special) { load(0, value); emit(write) }
      emit(0xe02a)
      val loop = pc
      emit(0x7001)
      for (r <- 0 to 15) emit(0x1100 | (r << 4) | r)
      emit(0x6203); emit(0x7140) // Preserve r0 in r2; second snapshot block.
      for (((_, read, _), i) <- special.zipWithIndex) { emit(read); emit(0x1100 | i) }
      emit(0x71c0); emit(0x6023); emit(0xe222)
      emit(0xa000 | (((loop - (pc + 4)) / 2).toInt & 0xfff)); emit(9)
      command(8); command(6)
      assertEquals(exchange(9L << 16), 0x42524b0cL)
      def checkContext(): Unit = {
        assertEquals(memory(0x404L), 0x400L)
        for (r <- 2 to 14) assertEquals(memory(0x400L + 4 * r), 0x20L + r)
        assertEquals(memory(0x43cL), 0x900L)
        for (((_, _, value), i) <- special.zipWithIndex)
          assertEquals(memory(0x440L + 4 * i), value)
      }
      cycles(5000); checkContext()
      for (_ <- 0 until 4) {
        command(15); command(12)
        assertEquals(exchange(0), 0x42524b0cL)
        assertEquals(dut.io.savedSp.toLong, 0x900L)
        assertEquals(exchange(9L << 16), 0x54471020L)
        cycles(5000); checkContext()
      }
      // Check the wire index against independently initialized application registers.
      command(15); command(12)
      assertEquals(exchange(0), 0x42524b0cL)
      def readReg(index: Int): Long = {
        exchange((index.toLong << 24) | (6L << 16))
        exchange(0)
      }
      for (r <- 3 to 14) assertEquals(readReg(if (r < 8) r else r + 7), 0x20L + r)
      for (
        (index, expected) <- Seq(
          9 -> special(0)._3,
          10 -> special(1)._3,
          12 -> special(2)._3,
          13 -> special(3)._3,
          14 -> special(4)._3
        )
      )
        assertEquals(readReg(index), expected)
      assertEquals(readReg(8), 0x301L, "ordinary STC.L captures the live application SR on entry")
      assertEquals(readReg(11), dut.io.savedPc.toLong)
      assertEquals(readReg(22), dut.io.savedSp.toLong)
      exchange((21L << 24) | (5L << 16)) // R14
      exchange(0x1234abcdL)
      exchange(9L << 16)
      cycles(5000)
      assertEquals(memory(0x438L), 0x1234abcdL)
      // Resume at a new PC and let application code publish the edited SR and SP.
      command(15); command(12)
      assertEquals(exchange(0), 0x42524b0cL)
      code ++= Seq(
        0x700L -> 0xd10f,
        0x702L -> 0x0002,
        0x704L -> 0x2102,
        0x706L -> 0x11f1,
        0x708L -> 0x001b
      )
      memory(0x740L) = 0x500L
      for ((index, value) <- Seq(11 -> 0x700L, 8 -> 0x201L, 22 -> 0x880L)) {
        exchange((index.toLong << 24) | (5L << 16))
        exchange(value)
      }
      exchange(9L << 16)
      cycles(5000)
      assertEquals(memory.get(0x500L), Some(0x201L))
      assertEquals(memory.get(0x504L), Some(0x880L))
      // Invalid handler or stack pointers keep admission held until local reset.
      for ((index, invalid) <- Seq(0 -> 0xe0010001L, 1 -> 0xdeadbeefL)) {
        command(7); cycles(100); command(5)
        exchange((image.size - 1) * 4)
        for ((word, i) <- image.zipWithIndex) exchange(if (i == index) busWord(invalid) else word)
        command(8); command(6); cycles(1000)
        assertEquals(status() & 0x90, 0x90L)
        assert(dut.io.hold.toBoolean)
        assert(!dut.io.mode.toBoolean)
      }
      command(7); cycles(100); command(5)
      exchange((image.size - 1) * 4)
      for (word <- image) exchange(word)
      command(8); command(6)
      assertEquals(exchange(0), 0x42524b0cL)
      assertEquals(dut.io.savedPc.toLong, 0x100L)
      assertEquals(dut.io.savedSp.toLong, 0x900L)
      assertEquals(exchange(9L << 16), 0x54471020L)
      cycles(5000); checkContext()
      // Both saved-PC opcodes take application illegal-instruction vector 4 outside ASE.
      for (opcode <- Seq(0x039b, 0x038b)) {
        command(7); cycles(100)
        code(0x100L)  = opcode
        code(0x102L)  = 0xaffe; code(0x104L)   = 9
        memory(0x10L) = 0x700L; memory(0x500L) = 0L
        code(0x700L)  = 0xd10f; code(0x702L)   = 0xe055 // destination, marker
        code(0x704L)  = 0x2102; code(0x706L)   = 0x001b
        command(8); command(6)
        assertEquals(exchange(9L << 16), 0x42524b0cL)
        cycles(5000)
        assertEquals(memory(0x500L), 0x55L)
      }
      // GO refills two halfwords. Either response can fault independently.
      memory(0x24L) = 0x780L
      code(0x780L) = 0x001b // SLEEP in the vector 9 handler
      code(0x746L) = 0x001b // SLEEP if both refills fall through
      for ((words, stackedPc) <- Seq(
          Set(0x740L) -> 0x742L, Set(0x744L) -> 0x744L, Set(0x740L, 0x744L) -> 0x742L
      )) {
        command(7); cycles(100); command(8); command(6)
        assertEquals(exchange(0), 0x42524b0cL)
        exchange((11L << 24) | (5L << 16)); exchange(0x742L)
        memory.remove(0x8f8L)
        val before = addressErrorVectors
        failingFetches = words
        exchange(9L << 16); cycles(1000)
        assertEquals(failingFetches, Set.empty[Long])
        assertEquals(addressErrorVectors, before + 1)
        assertEquals(memory.get(0x8f8L), Some(stackedPc))
      }
    }
  }
}
