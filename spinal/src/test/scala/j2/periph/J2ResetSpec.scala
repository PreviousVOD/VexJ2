package j2.periph

import spinal.core.sim._

class J2ResetSpec extends munit.FunSuite {
  for ((powerOnBits, releaseCycles) <- Seq((8, 3), (1, 2)))
    test(
      s"cold boot and asynchronous reset, counter bits=$powerOnBits, release cycles=$releaseCycles"
    ) {
      SimConfig.withVerilator.compile(new J2Reset(powerOnBits, releaseCycles)).doSim { dut =>
        val io = dut.io
        io.referenceClock #= false
        io.systemClock    #= false
        io.externalReset  #= false
        io.clockLocked    #= true
        sleep(2)

        def systemTick(): Unit = {
          io.systemClock #= true
          sleep(2)
          io.systemClock #= false
          sleep(2)
        }
        def referenceTick(): Unit = {
          io.referenceClock #= true
          sleep(2)
          io.referenceClock #= false
          sleep(2)
        }
        def release(): Unit = {
          for (_ <- 1 until releaseCycles) {
            systemTick()
            assert(io.reset.toBoolean)
          }
          systemTick()
          assert(!io.reset.toBoolean)
        }

        for (_ <- 1 until ((1 << powerOnBits) - 1)) {
          referenceTick()
          systemTick()
          assert(io.reset.toBoolean)
        }
        // Withhold the last reference edge long enough for an early release to propagate.
        for (_ <- 0 until releaseCycles) {
          systemTick()
          assert(io.reset.toBoolean)
        }
        referenceTick()
        release()
        for (_ <- 0 until releaseCycles) {
          referenceTick()
          systemTick()
          assert(!io.reset.toBoolean)
        }

        // Lose lock and restore it while the system clock is stopped.
        io.clockLocked #= false
        sleep(2)
        assert(io.reset.toBoolean)
        io.clockLocked #= true
        sleep(2)
        assert(io.reset.toBoolean)
        release()

        io.externalReset #= true
        sleep(2)
        assert(io.reset.toBoolean)
        for (_ <- 0 to releaseCycles) systemTick()
        assert(io.reset.toBoolean)
        io.clockLocked #= false
        sleep(2)
        io.externalReset #= false
        for (_ <- 0 to releaseCycles) systemTick()
        assert(io.reset.toBoolean)
        io.clockLocked #= true
        sleep(2)
        release()
      }
    }
}
