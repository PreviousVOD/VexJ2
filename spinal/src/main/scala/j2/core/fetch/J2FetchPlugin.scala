package j2.core.fetch

import j2.core.isa.J2Predecoder
import j2.core._
import j2.bus.J2AddressMap
import j2.bus.ahb5._
import spinal.core._
import spinal.lib.misc.plugin.FiberPlugin
import j2.core.udi.J2DebugPort
import spinal.core.fiber.Handle
import scala.language.postfixOps

final class J2FetchPlugin(masterId: Int = 0, udiEnabled: Boolean = false)
    extends FiberPlugin
    with J2FetchService {
  val allocation: Handle[Allocation] = during build new Allocation
  class Allocation extends Area {
    val port: J2FetchPort        = new J2FetchPort
    val instruction: UInt        = RegInit(U(0, 16 bits))
    val instructionPc: UInt      = RegInit(U(0, 32 bits))
    val next: UInt               = RegInit(U(0, 16 bits))
    val predecoder: J2Predecoder = new J2Predecoder
    predecoder.io.instruction := next
    val predecodeAddress: UInt = RegInit(U(0, 8 bits))
    val firstLine: UInt        = RegInit(U(0, 72 bits))
    val legal: Bool            = RegInit(False)
    val delaySlotIllegal: Bool = RegInit(False)
    val pending: Bool          = RegInit(False)
    val active: Bool           = RegInit(False)
    val addressSent: Bool      = RegInit(False)
    val address: UInt          = RegInit(U(0, 32 bits))
    val followingOpcode: UInt  = RegInit(U(0, 16 bits))
    val wordAddress: UInt      = RegInit(U(0, 30 bits))
    val wordValid: Bool        = RegInit(False)
    val fault: Bool            = RegInit(False)
    val nextFault: Bool        = RegInit(False)
    val faultPc: UInt          = RegInit(U(0, 32 bits))
    port.firstLine        := firstLine
    port.opcode           := instruction
    port.predecodeAddress := predecodeAddress
    port.legal            := legal
    port.delaySlotIllegal := delaySlotIllegal
    port.pc               := instructionPc
    port.active           := active
    port.pending          := pending
    port.fault            := fault
    port.faultPc          := faultPc
  }
  override def fetch: J2FetchPort = allocation.get.port

  val logic: Handle[Logic] = during build new Logic
  class Logic extends Area {
    val debug: J2DebugPort      = host[j2.core.udi.J2DebugService].debug
    val a: Allocation           = allocation.get
    val io: Ahb5Master          = host[J2CoreBusService].instructionBus
    val d: J2DecodePort         = host[J2DecodeService].decode
    val s: J2SchedulePort       = host[J2ScheduleService].schedule
    val e: J2ExecutePort        = host[J2ExecuteService].execute
    val pc: J2ArchitecturalPort = host[J2ArchitecturalService].architectural
    val t: J2TrapPort           = host[J2TrapService].trap
    val memory: J2MemoryPort    = host[J2MemoryService].memory
    val issue: Bool             = s.advance && d.instructionIssue && !a.active && !debug.hold
    val address: UInt           = Mux(d.instructionAddress, e.zbus, pc.sequentialPc)
    // Retain only the unused lower half of a successful sequential word fetch.
    // A redirect always refetches, including a target in the same word; this is
    // a prefetch buffer, not an instruction cache with persistent stale lines.
    val hit: Bool = a.wordValid && address(31 downto 2) === a.wordAddress &&
      address(1) && !address(0) && !d.instructionAddress
    a.port.loaded := s.advance && a.pending && (!debug.hold || debug.reload)
    a.port.issued := issue && !hit
    a.port.entryFault := t.inService &&
      ((a.active && a.addressSent && io.HREADY && io.HRESP) || (issue && address(0)))

    io.address.HADDR  := a.address & U(0xfffffffcL, 32 bits)
    io.address.HWRITE := False
    io.address.HSIZE  := 2
    io.address.HBURST := Ahb5Burst.SINGLE
    // Device apertures stay non-cacheable on both CPU ports.
    val deviceAccess: Bool =
      J2AddressMap.externalIp.hit(a.address) || J2AddressMap.ppb.hit(a.address)
    io.address.HPROT     := Mux(deviceAccess, B"0010", B"1010")
    io.address.HMASTER   := masterId
    io.address.HMASTLOCK := False
    // A pending prefetch must not enter the fabric behind our own TAS reservation.
    io.address.HTRANS := Mux(
      a.active && !a.addressSent && !memory.locked,
      Ahb5Trans.NONSEQ,
      Ahb5Trans.IDLE
    )
    io.HWDATA := 0
    when(a.active && !a.addressSent && !memory.locked && io.HREADY)(a.addressSent := True)
    val littleEndian: Bool = host[J2ResetService].reset.littleEndian
    val selected: Bits = Mux(a.address(1), io.HRDATA(31 downto 16), io.HRDATA(15 downto 0))
    when(a.active && a.addressSent && io.HREADY) {
      a.nextFault := io.HRESP
      a.next := Mux(
        io.HRESP,
        U(0x0009, 16 bits),
        J2Endian.convert(selected, littleEndian).asUInt
      )
      a.followingOpcode := J2Endian.convert(io.HRDATA(31 downto 16), littleEndian).asUInt
      a.wordAddress     := a.address(31 downto 2)
      a.wordValid       := !io.HRESP && !a.address(1)
      a.pending         := True
      a.active          := False
      a.addressSent     := False
    }
    when(s.advance) {
      when(d.startInstruction && a.fault && d.delaySlot) {
        a.faultPc := pc.metadata.resumePc
      }
      // A response is consumed only when ID advances, including fault metadata.
      when(a.pending && (!debug.hold || debug.reload)) {
        a.instruction := a.next
        // The response buffer is stable before ID consumes it. Classify there
        // and latch the first operation with its opcode for direct ID issue.
        a.firstLine        := a.predecoder.io.firstLine
        a.predecodeAddress := a.predecoder.io.address
        a.legal            := a.predecoder.io.legal
        a.delaySlotIllegal := a.predecoder.io.delaySlotIllegal
        if (udiEnabled) {
          // Both ASE PC transfers reuse the single-slot MOV Rm,Rn operation.
          val mov = j2.core.isa.J2PredecodeEntry.find(0x6003).get.address
          when(debug.mode && j2.core.udi.J2AsePc.matches(a.next)) {
            a.firstLine        := U(j2.core.microcode.J2MicrocodeData.entries(mov), 72 bits)
            a.predecodeAddress := mov
            a.legal            := True
            a.delaySlotIllegal := False
          }
        }
        a.instructionPc := a.address
        when(a.nextFault) {
          a.fault   := True
          a.faultPc := a.address
        }
        a.pending := False
      }
      when(issue) {
        a.address     := address
        a.active      := !hit && !address(0)
        a.addressSent := False
        a.wordValid   := False
        // A non-delayed redirect discards the prefetched fallthrough instruction,
        // including its error. Delayed redirects must retain the slot's fault.
        when(d.instructionAddress && !d.control.delayJump) {
          a.fault := False
        }
        when(hit) {
          a.next      := a.followingOpcode
          a.nextFault := False
          a.pending   := True
        }
        when(address(0)) {
          a.next      := 0x0009
          a.nextFault := True
          a.pending   := True
        }
      }
      when(t.acceptInternal)(a.fault := False)
    }
    when(debug.redirect.valid) {
      a.address   := debug.redirect.payload
      a.active    := True; a.addressSent := False; a.pending   := False
      a.wordValid := False; a.nextFault := False
      // Only the first redirect discards the old instruction. The second prefetches its successor.
      when(debug.swap.valid)(a.fault := False)
    }
    when(t.halted)(a.active := False)
  }
}
