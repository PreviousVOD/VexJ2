package j2.core.ppb

import j2.bus.J2Ahb
import j2.bus.J2Apb
import j2.core.ubc.J2Ubc
import spinal.core._
import spinal.core.sim._
import spinal.lib._
import j2.bus.ahb5.Ahb5Master
import scala.language.postfixOps

class J2AseMemorySpec extends munit.FunSuite {
  test("ASE RAM has BE32 lanes, bounded decode, reset retention and per-core isolation") {
    class Probe extends Component {
      val io: Io = new Io
      class Io extends Bundle {
        val buses: Vec[Ahb5Master] = Vec(slave(J2Ahb.manager()), 2)
      }
      for (n <- 0 until 2) {
        val fabric = new J2PpbFabric(n, 2)
        val bridge = new J2PpbBridge
        J2Ahb.connect(io.buses(n), bridge.io.bus)
        fabric.io.bus <> bridge.io.apb
        fabric.io.intc.PREADY  := True
        fabric.io.intc.PSLVERR := False
        fabric.io.intc.PRDATA  := 0
        for ((port, isAse) <- Seq(fabric.io.aseUbc -> true, fabric.io.userUbc -> false)) {
          val bank = new J2Ubc(isAse)
          J2Apb.connect(port, bank.io.bus)
          bank.io.observe           := False
          bank.io.instruction.valid := False; bank.io.instruction.payload := 0
          bank.io.data.valid        := False
          bank.io.data.payload.assignFromBits(B(0, bank.io.data.payload.getBitsWidth bits))
        }
      }
    }
    val compiled = SimConfig.withVerilator.compile(new Probe)
    compiled.doSim { dut =>
      for ((b, n) <- dut.io.buses.zipWithIndex) {
        b.address.HADDR   #= 0; b.address.HTRANS    #= 0; b.address.HWRITE #= false
        b.address.HSIZE   #= 2; b.address.HBURST    #= 0; b.address.HPROT  #= 3
        b.address.HMASTER #= n; b.address.HMASTLOCK #= false; b.HWDATA     #= 0
      }
      dut.clockDomain.clockSim #= false
      def edge(count: Int = 1): Unit = for (_ <- 0 until count) {
        dut.clockDomain.clockSim #= true; sleep(5)
        dut.clockDomain.clockSim #= false; sleep(5)
      }
      dut.clockDomain.assertReset(); edge(3); dut.clockDomain.deassertReset(); edge(2)
      def access(
          core: Int,
          offset: Int,
          data: Option[Long] = None,
          size: Int = 2,
          error: Boolean = false,
          instruction: Boolean = false
      ): Long = {
        val b = dut.io.buses(core)
        b.address.HADDR  #= (0xe0010000L + offset); b.address.HTRANS #= 2
        b.address.HWRITE #= data.nonEmpty; b.address.HSIZE           #= size
        b.address.HPROT  #= (if (instruction) 2 else 3)
        sleep(1); assert(b.HREADY.toBoolean); edge()
        b.address.HTRANS #= 0; b.HWDATA #= data.getOrElse(0L)
        var cycles = 0
        while ({ sleep(1); !b.HREADY.toBoolean } && cycles < 20) { edge(); cycles += 1 }
        assert(cycles < 20); assertEquals(b.HRESP.toBoolean, error)
        val value = b.HRDATA.toLong
        edge(); value
      }
      val userBbr = -0xfc60
      access(0, userBbr, Some(0x00540054L), size = 1)
      assertEquals(access(0, userBbr), 0x00540000L)
      assertEquals(access(0, userBbr, size = 1), 0x00540000L)
      access(0, userBbr, Some(0xffffffffL), size     = 0, error = true)
      access(0, userBbr + 2, Some(0xffffffffL), size = 1, error = true)
      assertEquals(access(0, userBbr), 0x00540000L)
      access(0, -0xfd60, size = 1, error = true) // ASE BBR remains word-wide
      access(0, 0, Some(0x11223344L)); access(1, 0, Some(0x88776655L))
      val aseBar  = -0xfe00
      val userBar = -0xfd00
      access(0, aseBar, Some(0x11111111L)); access(1, aseBar, Some(0x22222222L))
      access(0, userBar, Some(0x33333333L)); access(1, userBar, Some(0x44444444L))
      assertEquals(access(0, aseBar), 0x11111111L)
      assertEquals(access(1, aseBar), 0x22222222L)
      assertEquals(access(0, userBar), 0x33333333L)
      assertEquals(access(1, userBar), 0x44444444L)
      access(0, 1, Some(0xaaaaaaaaL), size = 0)
      access(0, 2, Some(0xbbccbbccL), size = 1)
      assertEquals(access(0, 0, instruction = true), 0x11aabbccL)
      assertEquals(access(1, 0), 0x88776655L)
      access(0, 0xffc, Some(0xdeadbeefL)); assertEquals(access(0, 0xffc), 0xdeadbeefL)
      access(0, 1, Some(0xffffffffL), size = 1, error                       = true)
      access(0, 2, Some(0xffffffffL), size = 2, error                       = true)
      access(0, 0, size                    = 3, error                       = true)
      access(0, -4, error                  = true); access(0, 0x1000, error = true)
      assertEquals(access(0, 0), 0x11aabbccL)
      dut.clockDomain.assertReset(); edge(3)
      dut.clockDomain.deassertReset(); edge()
      assertEquals(access(0, 0), 0x11aabbccL)
      assertEquals(access(1, 0), 0x88776655L)
      assertEquals(access(0, aseBar), 0L)
      assertEquals(access(1, userBar), 0L)
    }
  }
}
