package j2.core.execute

import j2.core._
import j2.bus.J2AddressMap
import j2.bus.ahb5._
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin
import spinal.core.fiber.Handle
import scala.language.postfixOps

final class J2MemoryPlugin(masterId: Int = 1) extends FiberPlugin with J2MemoryService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val port: J2MemoryPort = new J2MemoryPort
    val wbData: UInt       = RegInit(U(0, 32 bits))
    val maData: UInt       = RegInit(U(0, 32 bits))
    val wbValid: Bool      = RegInit(True)
    val maValid: Bool      = RegInit(True)
    val pending: Bool      = RegInit(False)
    val active: Bool       = RegInit(False)
    val locked: Bool       = RegInit(False)
    val fault: Bool        = RegInit(False)
    val addressSent: Bool  = RegInit(False)
    val lockFinished: Bool = RegInit(False)
    val faultPc: UInt      = RegInit(U(0, 32 bits))
    port.read      := wbData
    port.readValid := wbValid
    port.active    := active
    port.locked    := locked
    port.fault     := fault
    port.faultPc   := faultPc
  }
  override def memory: J2MemoryPort = allocation.get.port

  val logic: Handle[Logic] = during build new Logic
  class Logic extends Area {
    val a: Allocation       = allocation.get
    val io: Ahb5Master      = host[J2CoreBusService].dataBus
    val s: J2SchedulePort   = host[J2ScheduleService].schedule
    val e: J2ExecutePort    = host[J2ExecuteService].execute
    val t: J2TrapPort       = host[J2TrapService].trap
    val ma: J2MemoryRequest = s.state.maRequest
    val ex: J2ExControl     = s.state.ex
    val issue: Bool         = s.advance && s.state.exAction.memoryIssue && !a.active && !a.fault
    val misaligned: Bool =
      (ex.memorySize === J2MemSize.WORD && e.memoryAddress(0)) ||
        (ex.memorySize === J2MemSize.LONG && e.memoryAddress(1 downto 0) =/= 0)
    a.port.issued := issue
    a.port.entryFault := t.inService && ((a.active && a.addressSent && io.HREADY && io.HRESP) || (issue && misaligned))

    io.address.HADDR := ma.address
    val boot: Boot = new Boot
    class Boot extends Area {
      val reset: J2ResetPort = host[J2ResetService].reset
      val captured: Bool     = RegInit(False)
      val vectorPc: UInt     = Reg(UInt(32 bits)) init 0
      val vectorSp: UInt     = Reg(UInt(32 bits)) init 0
      val remaining: UInt    = Reg(UInt(2 bits)) init 2
      // Snapshot once on leaving reset; running writes affect only the next reset.
      when(!captured) {
        vectorPc := reset.vector
        vectorSp := reset.vector + 4
        captured := True
      }
      when(remaining === 2)(io.address.HADDR := vectorPc)
      when(remaining === 1)(io.address.HADDR := vectorSp)
      when(a.active && a.addressSent && io.HREADY && remaining =/= 0) {
        remaining := Mux(io.HRESP, U(0, 2 bits), remaining - 1)
      }
    }
    io.address.HWRITE := ma.write
    io.address.HSIZE := ma.size.mux(
      J2MemSize.BYTE -> U(0, 3 bits),
      J2MemSize.WORD -> U(1, 3 bits),
      J2MemSize.LONG -> U(2, 3 bits)
    )
    io.address.HBURST := Ahb5Burst.SINGLE
    // Both shared IP and private PPB data accesses are non-cacheable.
    val deviceAccess: Bool =
      J2AddressMap.externalIp.hit(io.address.HADDR) || J2AddressMap.ppb.hit(io.address.HADDR)
    io.address.HPROT     := Mux(deviceAccess, B"0011", B"1011")
    io.address.HMASTER   := masterId
    io.address.HMASTLOCK := a.locked
    io.address.HTRANS    := Mux(a.active && !a.addressSent, Ahb5Trans.NONSEQ, Ahb5Trans.IDLE)
    val writeOperand: Bits = ma.size.mux(
      J2MemSize.BYTE -> Cat(
        ma.data(7 downto 0),
        ma.data(7 downto 0),
        ma.data(7 downto 0),
        ma.data(7 downto 0)
      ).asBits,
      J2MemSize.WORD -> Cat(ma.data(15 downto 0), ma.data(15 downto 0)).asBits,
      J2MemSize.LONG -> ma.data.asBits
    )
    val littleEndian: Bool = boot.reset.littleEndian
    io.HWDATA := J2Endian.convert(writeOperand, littleEndian)
    when(a.active && !a.addressSent && io.HREADY)(a.addressSent := True)
    val byte: Bits = ma
      .address(1 downto 0)
      .mux(
        0 -> io.HRDATA(31 downto 24),
        1 -> io.HRDATA(23 downto 16),
        2 -> io.HRDATA(15 downto 8),
        3 -> io.HRDATA(7 downto 0)
      )
    val selected: Bits = Mux(ma.address(1), io.HRDATA(15 downto 0), io.HRDATA(31 downto 16))
    val word: Bits     = J2Endian.convert(selected, littleEndian)
    val longword: Bits = J2Endian.convert(io.HRDATA, littleEndian)
    val aligned: UInt = ma.size.mux(
      J2MemSize.BYTE -> byte.asSInt.resize(32).asUInt,
      J2MemSize.WORD -> word.asSInt.resize(32).asUInt,
      J2MemSize.LONG -> longword.asUInt
    )
    // Successful operand observations, before the private/external split. These
    // are comparison events, not a promise that the instruction group has retired.
    a.port.completed.valid := a.active && a.addressSent && io.HREADY && !io.HRESP &&
      !t.inService && boot.remaining === 0
    a.port.completed.address := ma.address
    a.port.completed.write   := ma.write
    a.port.completed.size    := io.address.HSIZE.resized
    a.port.completed.data := Mux(
      ma.write,
      writeOperand,
      ma.size.mux(
        J2MemSize.BYTE -> (byte ## byte ## byte ## byte),
        J2MemSize.WORD -> (word ## word),
        J2MemSize.LONG -> longword
      )
    )
    // MA captures the final AHB response even while slots are stopped.
    // An ERROR result travels to WB without architectural writeback.
    when(a.active && a.addressSent && io.HREADY) {
      a.maValid := !io.HRESP
      // Release on completion, even when IF is waiting behind this reservation.
      // Suppress reassertion by the retained EX microstep until it advances.
      when(a.locked && (ma.write || io.HRESP)) {
        a.locked       := False
        a.lockFinished := True
      }
      when(io.HRESP)(a.fault := True)
      a.maData      := aligned
      a.pending     := True
      a.active      := False
      a.addressSent := False
    }
    when(s.advance) {
      // The same slot moves MA control/metadata into WB in J2PipelineLogic.
      when(a.pending) {
        a.wbData  := a.maData
        a.wbValid := a.maValid
        a.pending := False
      }
      when(issue) {
        a.active      := !misaligned
        a.addressSent := False
        when(misaligned) {
          a.fault   := True
          a.maValid := False
          a.pending := True
          a.maData  := 0
        }
        a.faultPc := s.state.exMetadata.resumePc
      }
      when(!ex.memoryLock) { a.locked := False; a.lockFinished := False }
        .elsewhen(!a.lockFinished)(a.locked := True)
      when(t.acceptInternal) {
        a.fault  := False
        a.locked := False
      }
    }
    when(t.halted) {
      a.active := False
      a.locked := False
    }
  }
}
