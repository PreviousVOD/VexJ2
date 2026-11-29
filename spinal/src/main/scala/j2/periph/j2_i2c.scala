package j2.periph

import j2.bus.J2Apb
import j2.bus.apb.Apb4
import spinal.core._
import spinal.lib._
import scala.language.postfixOps

/** Byte-oriented SH7216 IIC3 model. Instantiate in the APB PCLK domain (Pφ). */
final class j2_i2c extends Component {
  class Io extends Bundle {
    val bus: Apb4         = slave(J2Apb())
    val scl: Bool         = in Bool ()
    val sda: Bool         = in Bool ()
    val sclDriveLow: Bool = out Bool ()
    val sdaDriveLow: Bool = out Bool ()
    // TXI, TEI, RXI, NAKI, STPI in ascending bit order.
    val interrupt: Bits = out Bits (5 bits)
  }
  val io: Io = new Io

  private val control         = Reg(Bits(8 bits)) init 0
  private val enabled         = control(7)
  private val lastReceive     = control(6)
  private val masterMode      = control(5)
  private val transmit        = control(4)
  private val resetControl    = RegInit(False)
  private val active          = enabled && !resetControl
  private val manualSdaLow    = RegInit(False)
  private val enables         = Reg(Bits(8 bits)) init 0
  private val ackReceived     = RegInit(False)
  private val status          = Reg(Bits(8 bits)) init 0
  private val generalCall     = status(0)
  private val addressMatch    = status(1)
  private val arbitrationLost = status(2)
  private val stopDetected    = status(3)
  private val nackDetected    = status(4)
  private val rxFull          = status(5)
  private val txEnd           = status(6)
  private val txEmpty         = status(7)
  private val observed        = Reg(Bits(8 bits)) init 0
  private val address         = Reg(Bits(7 bits)) init 0
  private val txData          = Reg(Bits(8 bits)) init 255
  private val txPending       = RegInit(False)
  private val rxData          = Reg(Bits(8 bits)) init 255
  private val filterLong       = RegInit(False)

  private def filtered(pin: Bool): Bool = {
    val sample   = BufferCC(pin, init = True, bufferDepth = 2)
    val previous = RegNext(sample) init True
    val oldest   = RegNext(previous) init True
    val result   = RegInit(True)
    when(previous === sample && (!filterLong || oldest === sample))(result := sample)
    result
  }
  private val scl         = filtered(io.scl)
  private val sda         = filtered(io.sda)
  private val previousScl = RegNext(scl) init True
  private val previousSda = RegNext(sda) init True
  private val rising      = scl && !previousScl
  private val falling     = !scl && previousScl
  private val start       = scl && previousScl && previousSda && !sda
  private val stop        = scl && previousScl && !previousSda && sda
  private val busy        = RegInit(False)
  when(start)(busy := True)
  when(stop)(busy  := False)

  // A read has no APB byte strobes. Isolate the side-effecting ICDRR in its own word.
  private val valid = io.bus.PADDR(1 downto 0) === 0 && io.bus.PADDR <= 0x20
  io.bus.PREADY  := True
  io.bus.PSLVERR := io.bus.access && !valid
  io.bus.PRDATA  := 0
  private def read(offset: Int): Bool = io.bus.fire && !io.bus.PWRITE && io.bus.PADDR === offset
  private def write(offset: Int): Bool =
    io.bus.fire && io.bus.PWRITE && io.bus.PADDR === offset && io.bus.PSTRB(3)
  private val data    = io.bus.PWDATA(31 downto 24)
  private val writeTx = write(0x18)
  private val readRx  = read(0x1c)
  private val cr2 =
    busy ## True ## !io.sdaDriveLow ## True ## !io.sclDriveLow ## True ## resetControl ## True
  switch(io.bus.PADDR) {
    is(0x00)(io.bus.PRDATA(31 downto 24) := control)
    is(0x04)(io.bus.PRDATA(31 downto 24) := cr2)
    is(0x08)(io.bus.PRDATA(31 downto 24) := B(0x38, 8 bits))
    is(0x0c)(io.bus.PRDATA(31 downto 24) := enables(7 downto 2) ## ackReceived ## enables(0))
    is(0x10)(io.bus.PRDATA(31 downto 24) := status)
    is(0x14)(io.bus.PRDATA(31 downto 24) := address ## False)
    is(0x18)(io.bus.PRDATA(31 downto 24) := txData)
    is(0x1c)(io.bus.PRDATA(31 downto 24) := rxData)
    is(0x20)(io.bus.PRDATA(24)           := filterLong)
  }
  when(write(0x00)) {
    control := data
    when(!transmit && data(4))(txEmpty := True)
  }
  when(write(0x04)) {
    resetControl := data(1)
    when(!data(4))(manualSdaLow := !data(5))
  }
  when(write(0x0c))(enables := data & B(0xfd, 8 bits))
  when(read(0x10))(observed := status)
  when(write(0x10)) {
    status   := status & (data | ~observed)
    observed := observed & data
  }
  when(write(0x14))(address := data(7 downto 1))
  when(writeTx) {
    txData               := data
    txPending            := True
    status(7 downto 6)   := 0
    observed(7 downto 6) := 0
  }
  when(readRx) {
    rxFull      := False
    observed(5) := False
  }
  when(write(0x20))(filterLong := data(0))

  // The holding and shift registers permit software to queue the following byte.
  private val shift    = Reg(Bits(8 bits)) init 0
  private val bitIndex = Reg(UInt(4 bits)) init 0
  private val ackBit   = bitIndex === 8
  private def loadTx(): Unit = {
    shift     := txData
    txPending := writeTx
    txEmpty   := !writeTx
  }
  private def finishTx(): Unit = {
    ackReceived   := sda
    when(!txPending && !writeTx)(txEnd   := True)
    when(enables(2) && sda)(nackDetected := True)
  }

  private object Master extends SpinalEnum {
    val idle: SpinalEnumElement[Master.type]        = newElement()
    val startHigh: SpinalEnumElement[Master.type]   = newElement()
    val startHold: SpinalEnumElement[Master.type]   = newElement()
    val between: SpinalEnumElement[Master.type]     = newElement()
    val restartLow: SpinalEnumElement[Master.type]  = newElement()
    val bitLow: SpinalEnumElement[Master.type]      = newElement()
    val bitHigh: SpinalEnumElement[Master.type]     = newElement()
    val stopLow: SpinalEnumElement[Master.type]     = newElement()
    val stopHigh: SpinalEnumElement[Master.type]    = newElement()
    val stopRelease: SpinalEnumElement[Master.type] = newElement()
  }
  private val phase        = RegInit(Master.idle)
  private val sclLow       = RegInit(False)
  private val sdaLow       = RegInit(False)
  private val sending      = RegInit(False)
  private val rxRequest    = RegInit(False)
  private val rxStarted    = RegInit(False)
  private val startPending = RegInit(False)
  private val stopPending  = RegInit(False)

  private val halfPeriods = Vec(
    Seq(32, 36, 42, 46, 50, 54, 60, 62, 128, 144, 168, 184, 200, 216, 240, 248)
      .map(n => U(n - 1, 8 bits))
  )
  private val reload = halfPeriods(control(3 downto 0).asUInt)
  // Compensate the synchronized, filtered SCL feedback in the high phase.
  private val highReload = reload - Mux(filterLong, U(5, 8 bits), U(4, 8 bits))
  private val timer      = Reg(UInt(8 bits)) init 0
  private val elapsed    = timer === 0
  // IIC3 figures 19.5–19.6 place SDA transitions inside SCL low. J2 uses
  // the first quarter of the CKS-selected low phase to hold the previous bit.
  private val dataPhase     = reload - (reload >> 2)
  private val canChangeData = !scl && timer <= dataPhase
  // Start timing high phases when the resolved clock rises, including after clock stretching.
  private val waitingHigh =
    phase === Master.bitHigh || phase === Master.startHigh || phase === Master.stopHigh
  when(waitingHigh && !scl)(timer := highReload)
    .elsewhen(!elapsed)(timer := timer - 1)

  private val conditionCommand = write(0x04) && !data(6) && !data(1) && active && masterMode
  when(conditionCommand) {
    when(data(7) && (phase =/= Master.idle || !busy))(startPending := True)
    when(!data(7) && phase =/= Master.idle)(stopPending            := True)
  }
  when(readRx && active && masterMode && !transmit && phase =/= Master.idle && !rxStarted) {
    rxRequest := True
    rxStarted := True
  }

  switch(phase) {
    is(Master.idle) {
      when(startPending && !busy && scl && sda) {
        phase        := Master.startHigh
        timer        := reload
        startPending := False
        rxStarted    := False
      }
    }
    is(Master.startHigh) {
      when(elapsed && scl && sda) {
        sdaLow := True
        phase  := Master.startHold
        timer  := reload
        when(!txPending && !writeTx)(txEmpty := True)
      }
    }
    is(Master.startHold) {
      when(elapsed) {
        sclLow := True
        timer  := reload
        phase  := Master.between
      }
    }
    is(Master.between) {
      when(canChangeData) {
        when(stopPending) {
          sdaLow      := True
          timer       := reload
          stopPending := False
          phase       := Master.stopLow
        }.elsewhen(startPending) {
          sdaLow       := False
          timer        := reload
          startPending := False
          rxStarted    := False
          phase        := Master.restartLow
        }.elsewhen((transmit && txPending && !nackDetected) || (!transmit && rxRequest)) {
          // Also give a byte supplied after a software wait its normal setup time.
          timer    := dataPhase
          sending  := transmit
          bitIndex := 0
          when(transmit)(loadTx())
          rxRequest := False
          phase     := Master.bitLow
        }.otherwise {
          sdaLow := False
        }
      }
    }
    is(Master.restartLow) {
      when(elapsed) {
        sclLow := False
        phase  := Master.startHigh
        timer  := reload
      }
    }
    is(Master.bitLow) {
      when(canChangeData) {
        sdaLow := Mux(ackBit, !sending && !enables(0), sending && !shift(7))
        // Stretch before the ninth clock until ICDRR can accept the new byte.
        when(elapsed && (sending || !ackBit || !rxFull)) {
          sclLow := False
          timer  := highReload
          phase  := Master.bitHigh
        }
      }
    }
    is(Master.bitHigh) {
      when(rising) {
        when(ackBit) {
          when(sending)(finishTx()).otherwise {
            rxData    := shift
            rxFull    := True
            rxRequest := !lastReceive
          }
        }.otherwise {
          shift := shift(6 downto 0) ## sda
        }
      }
      // Another controller may end the shared high period before our divider does.
      when((scl && elapsed) || falling) {
        sclLow := True
        timer  := reload
        when(ackBit)(phase := Master.between).otherwise {
          bitIndex := bitIndex + 1
          phase    := Master.bitLow
        }
      }
    }
    is(Master.stopLow) {
      when(elapsed) {
        sclLow := False
        phase  := Master.stopHigh
        timer  := reload
      }
    }
    is(Master.stopHigh) {
      when(elapsed && scl) {
        sdaLow := False
        phase  := Master.stopRelease
      }
    }
    is(Master.stopRelease) {
      when(stop) {
        stopDetected := True
        txPending    := False
        rxStarted    := False
        rxRequest    := False
        phase        := Master.idle
      }
    }
  }
  private val drivingBit = (sending && !ackBit) || (!sending && ackBit)
  private val lost = (phase === Master.bitHigh && rising && drivingBit && !sdaLow && !sda) ||
    (phase === Master.startHigh && start)
  when(lost) {
    arbitrationLost     := True
    control(5 downto 4) := 0
  }
  when(!active || !masterMode || lost) {
    phase        := Master.idle
    sclLow       := False
    sdaLow       := False
    startPending := False
    stopPending  := False
    rxRequest    := False
    rxStarted    := False
  }

  // Target mode follows edges of the resolved bus. Apply data and ACK only during SCL low.
  private object Target extends SpinalEnum {
    val idle: SpinalEnumElement[Target.type]       = newElement()
    val receive: SpinalEnumElement[Target.type]    = newElement()
    val ackSetup: SpinalEnumElement[Target.type]   = newElement()
    val ackHigh: SpinalEnumElement[Target.type]    = newElement()
    val ackEnd: SpinalEnumElement[Target.type]     = newElement()
    val waitRx: SpinalEnumElement[Target.type]     = newElement()
    val waitTx: SpinalEnumElement[Target.type]     = newElement()
    val txSetup: SpinalEnumElement[Target.type]    = newElement()
    val txHigh: SpinalEnumElement[Target.type]     = newElement()
    val txAckSetup: SpinalEnumElement[Target.type] = newElement()
    val txAckHigh: SpinalEnumElement[Target.type]  = newElement()
    val txAckEnd: SpinalEnumElement[Target.type]   = newElement()
  }
  private val target       = RegInit(Target.idle)
  private val targetSclLow = RegInit(False)
  private val targetSdaLow = RegInit(False)
  private val addressFrame = RegInit(False)
  private val selected     = RegInit(False)
  private val reply        = RegInit(False)
  private val readAddress  = addressFrame && shift(0)
  private def prepareTargetAck(): Unit = {
    reply        := !enables(0)
    targetSdaLow := !enables(0)
    target       := Target.ackHigh
  }
  when(!masterMode && active) {
    switch(target) {
      is(Target.receive) {
        when(rising) {
          shift    := shift(6 downto 0) ## sda
          when(bitIndex === 7)(target := Target.ackSetup)
          bitIndex := bitIndex + 1
        }
      }
      is(Target.ackSetup) {
        when(falling) {
          val matched = shift(7 downto 1) === address || shift === 0
          when(!addressFrame || matched) {
            selected := True
            when(!readAddress && rxFull && !readRx) {
              // Keep the new byte in the shifter until ICDRR can accept it.
              targetSclLow := True
              target       := Target.waitRx
            }.otherwise(prepareTargetAck())
          }.otherwise(target := Target.idle)
        }
      }
      is(Target.ackHigh) {
        when(elapsed)(targetSclLow := False)
        when(rising) {
          when(addressFrame) {
            addressMatch := True
            when(shift === 0)(generalCall := True)
          }
          when(readAddress) {
            control(4) := True
            txEmpty    := !txPending
          }.otherwise {
            rxData := shift
            rxFull := True
          }
          target := Target.ackEnd
        }
      }
      is(Target.ackEnd) {
        when(falling) {
          targetSdaLow := False
          addressFrame := False
          bitIndex     := 0
          when(!reply)(target := Target.idle).elsewhen(readAddress) {
            targetSclLow := True
            target       := Target.waitTx
          }.otherwise(target := Target.receive)
        }
      }
      is(Target.waitRx) {
        when(!rxFull) {
          prepareTargetAck()
          timer := reload
        }
      }
      is(Target.waitTx) {
        when(!transmit) {
          when(readRx) {
            targetSclLow := False
            target       := Target.idle
          }
        }.elsewhen(txPending) {
          loadTx()
          targetSdaLow := !txData(7)
          timer        := reload
          target       := Target.txHigh
        }
      }
      is(Target.txHigh) {
        // After stretching for ICDRT, give the first data bit a full setup period.
        when(elapsed)(targetSclLow := False)
        when(rising) {
          shift    := shift(6 downto 0) ## False
          bitIndex := bitIndex + 1
          target   := Mux(bitIndex === 7, Target.txAckSetup, Target.txSetup)
        }
      }
      is(Target.txSetup) {
        when(falling) {
          targetSdaLow := !shift(7)
          target       := Target.txHigh
        }
      }
      is(Target.txAckSetup) {
        when(falling) {
          targetSdaLow := False
          target       := Target.txAckHigh
        }
      }
      is(Target.txAckHigh) {
        when(rising) {
          finishTx()
          target := Target.txAckEnd
        }
      }
      is(Target.txAckEnd) {
        // Firmware can complete the TRS-clear/dummy-read sequence during SCL high.
        when(!transmit && readRx)(target := Target.idle)
        when(falling) {
          bitIndex := 0
          when((ackReceived && enables(2)) || (!transmit && readRx)) {
            target := Target.idle
          }.otherwise {
            targetSclLow := True
            target       := Target.waitTx
          }
        }
      }
    }
    when(start || stop) {
      target       := Mux(start, Target.receive, Target.idle)
      addressFrame := start
      targetSdaLow := False
      targetSclLow := False
      selected     := False
      bitIndex     := 0
      control(4)   := False
      when(stop && selected)(stopDetected := True)
    }
  }.otherwise {
    target       := Target.idle
    targetSdaLow := False
    targetSclLow := False
    selected     := False
  }

  when(!active || lost)(txPending := False)
  when(resetControl) {
    status              := 0
    observed            := 0
    ackReceived         := False
    manualSdaLow        := False
    control(5 downto 4) := 0
    busy                := False
  }
  io.sclDriveLow := active && (sclLow || targetSclLow)
  io.sdaDriveLow := active && (sdaLow || targetSdaLow || manualSdaLow)
  io.interrupt := RegNext(
    (enables(3) && stopDetected) ##
      (enables(4) && (nackDetected || arbitrationLost)) ##
      (enables(5) && rxFull) ##
      (enables(6) && txEnd) ##
      (enables(7) && txEmpty)
  ) init 0
}
