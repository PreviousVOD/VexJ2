package j2.core.ppb

import j2.bus.apb._
import spinal.core._
import spinal.core.sim._
import spinal.lib._

class J2SystemInfoSpec extends munit.FunSuite {
  test("packed identity is private, read-only, with zero reserved registers") {
    class Probe extends Component {
      val io: Io = new Io
      class Io extends Bundle {
        val buses: Vec[Apb4] = Vec(slave(Apb4(Apb4Config(8, 32))), 5)
      }
      for (i <- 0 until 5) {
        val info = new J2SystemInfo(if (i == 0) 0 else i - 1, if (i == 0) 1 else 4)
        info.io.bus <> io.buses(i)
      }
    }
    SimConfig.withVerilator.compile(new Probe).doSim { dut =>
      dut.clockDomain.forkStimulus(10)
      for (bus <- dut.io.buses) {
        bus.PSEL  #= 0; bus.PENABLE #= false; bus.PWRITE #= false
        bus.PADDR #= 0; bus.PWDATA  #= 0; bus.PSTRB      #= 0; bus.PPROT #= 0
      }
      dut.clockDomain.waitSampling(5)
      for ((bus, i) <- dut.io.buses.zipWithIndex) {
        val expected = if (i == 0) 0x10000L else 0x40000L + i - 1
        sleep(1)
        assertEquals(bus.PRDATA.toLong, expected)
        bus.PSEL #= 1; bus.PWRITE #= true; bus.PWDATA #= 0xffffffffL; bus.PSTRB #= 15
        dut.clockDomain.waitSampling()
        bus.PENABLE #= true
        dut.clockDomain.waitSampling()
        bus.PSEL #= 0; bus.PENABLE #= false
        sleep(1)
        assert(bus.PREADY.toBoolean && !bus.PSLVERR.toBoolean)
        assertEquals(bus.PRDATA.toLong, expected)
        for (offset <- Seq(1, 4, 8, 252)) {
          bus.PADDR #= offset; sleep(1)
          assertEquals(bus.PRDATA.toLong, 0L)
        }
      }
    }
  }
}
