package j2.core.udi

import spinal.core._
import spinal.core.sim._
import spinal.lib._
import scala.language.postfixOps

class J2TunneledTransportSpec extends munit.FunSuite {
  private class Probe extends Component {
    val user: J2UserScan = slave(J2UserScan())
    val ready: Bool = in Bool ()
    val writes: UInt = out UInt (8 bits)
    val commands: UInt = out UInt (8 bits)
    val lastWord: Bits = out Bits (32 bits)
    val instruction: Bits = out Bits (16 bits)
    private val tunnel = new J2TunneledTransport
    private val tap = new J2UdiTap(0x04a3200f)
    tunnel.user <> user
    tap.scan <> tunnel.scan
    tap.host.status := 0
    tap.host.data := B(0x90123471L, 32 bits)
    tap.host.transferReady := ready
    tap.host.loaderHeader := False
    private val writeCount = Reg(UInt(8 bits)) init 0
    private val commandCount = Reg(UInt(8 bits)) init 0
    when(tap.host.received.valid)(writeCount := writeCount + 1)
    when(tap.host.command.valid)(commandCount := commandCount + 1)
    writes := writeCount
    commands := commandCount
    lastWord := RegNextWhen(tap.host.received.payload, tap.host.received.valid)
    instruction := tap.host.instruction
  }

  test("USER frames preserve scan widths, captured readiness and one commit per valid update") {
    SimConfig.withVerilator.compile(new Probe).doSim { dut =>
      val user = dut.user
      def tick(): Unit = {
        dut.clockDomain.clockSim #= false
        sleep(3)
        dut.clockDomain.clockSim #= true
        sleep(3)
      }
      user.capture #= false
      user.shift #= false
      user.update #= false
      user.tapReset #= false
      user.tdi #= false
      dut.ready #= true
      dut.clockDomain.assertReset()
      tick()
      dut.clockDomain.deassertReset()
      def frame(dr: Boolean, width: Int, value: Long, clocks: Int = -1, trailer: Int = 0,
                afterCapture: () => Unit = () => ()): Long = {
        val bits = (BigInt(trailer) << (8 + width)) | (BigInt(value) << 8) |
          BigInt((width << 1) | (if (dr) 1 else 0))
        user.capture #= true
        tick()
        user.capture #= false
        var reply = BigInt(0)
        for (i <- 0 until (if (clocks < 0) width + 12 else clocks)) {
          if (i == 8) afterCapture()
          user.shift #= true
          user.tdi #= bits.testBit(i)
          sleep(1)
          if (user.tdo.toBoolean) reply = reply.setBit(i)
          tick()
          user.shift #= false
          if (i % 3 == 1) tick() // Pause, including between payload and trailer.
        }
        user.update #= true
        tick()
        user.update #= false
        tick()
        ((reply >> 9) & ((BigInt(1) << width) - 1)).toLong
      }
      assertEquals(frame(false, 16, 0xeffd), 0xeffdL)
      assertEquals(frame(true, 32, 0), 0x04a3200fL)
      assertEquals(frame(false, 4, 0xf), 0xdL)
      assertEquals(frame(true, 4, 0xb), 6L)
      frame(false, 16, 0xfeff) // Same complete SDIR as the preceding short instruction.
      assertEquals(dut.commands.toInt, 1)
      assertEquals(frame(false, 8, 0x0f), 0xfdL)
      dut.ready #= false
      assertEquals(frame(true, 3, 0, afterCapture = () => { dut.ready #= true }), 0L)
      assertEquals(frame(true, 3, 0), 1L)
      assertEquals(frame(true, 32, 0x8912502bL), 0x90123471L)
      assertEquals(dut.writes.toInt, 1)
      assertEquals(dut.lastWord.toLong, 0x8912502bL)
      for ((width, clocks, trailer) <- Seq((32, 43, 0), (32, 45, 0), (32, 44, 1), (0, 12, 0), (33, 45, 0))) {
        frame(false, 16, 0x0ffd)
        frame(true, 3, 0)
        frame(true, width, 0xabc, clocks, trailer)
        assertEquals(dut.writes.toInt, 1)
        assertEquals(dut.instruction.toInt, 0xeffd)
      }
    }
  }
}
