package j2.core.ubc

import j2.bus.apb._
import spinal.core._
import spinal.lib._
import scala.language.postfixOps

/** SH-2A channelized offsets. Unknown ASE subflags and monitor controls stay reserved. */
object J2UbcRegisters {
  val brcr: Int                 = 0xc0
  val aseEnable: Int            = 0xcc
  val aseStatus: Int            = 0xf0
  val userBbrShift: Int         = 0
  def bar(channel: Int): Int    = channel * 0x10
  def bamr(channel: Int): Int   = bar(channel) + 4
  def bdr(channel: Int): Int    = bar(channel) + 8
  def bdmr(channel: Int): Int   = bar(channel) + 12
  def bbr(channel: Int): Int    = 0xa0 + channel * 0x10
  def pcbBit(channel: Int): Int = 5 + channel
  // Only one logical match flag per full ASE channel is implemented from each
  // recovered aggregate mask (0x000c00a0 / 0x00030050); other subflags read zero.
  def statusBit(ase: Boolean, channel: Int): Int =
    if (!ase) 15 - channel else if (channel < 2) 5 - channel else 17 - channel
  def count(ase: Boolean): Int = if (ase) 10 else 2

  def header: String = {
    val map = j2.core.ppb.J2Ppb
    val constants = Seq(
      "J2_ASE_RAM_BASE" -> map.aseMemory.base,
      "J2_ASE_RAM_BYTES" -> map.aseMemory.size,
      "J2_ASE_UBC_BASE" -> map.aseUbc.base,
      "J2_USER_UBC_BASE" -> map.userUbc.base,
      "J2_ASE_UBC_CHANNELS" -> BigInt(count(true)),
      "J2_USER_UBC_CHANNELS" -> BigInt(count(false)),
      "J2_UBC_BRCR" -> BigInt(brcr),
      "J2_UBC_ASE_ENABLE" -> BigInt(aseEnable),
      "J2_UBC_ASE_STATUS" -> BigInt(aseStatus),
      "J2_UBC_BBR0" -> BigInt(bbr(0)),
      "J2_UBC_BBR1" -> BigInt(bbr(1)),
      "J2_USER_UBC_BBR_WORD_SHIFT" -> BigInt(userBbrShift),
      "J2_UBC_BBR_INSTRUCTION" -> BigInt(0x54),
      "J2_UBC_BBR_DATA_READ" -> BigInt(0x64),
      "J2_UBC_BBR_DATA_WRITE" -> BigInt(0x68),
      "J2_UBC_BBR_DBE" -> BigInt(0x1000),
      "J2_UBC_BBR_UBID" -> BigInt(0x2000)
    ) ++ (0 until 3).map(n => s"J2_UBC_PCB$n" -> (BigInt(1) << pcbBit(n))) ++
      (0 until 10).map(n => s"J2_ASE_UBC_CMF$n" -> (BigInt(1) << statusBit(true, n))) ++
      (0 until 2).map(n => s"J2_USER_UBC_CMF$n" -> (BigInt(1) << statusBit(false, n)))
    val width = constants.map(_._1.length).max
    val body = constants
      .map { case (name, value) =>
        s"#define ${name.padTo(width, ' ')} UINT32_C(0x${value.toString(16)})"
      }
      .mkString("\n")
    s"""/* Generated from J2Ppb and J2UbcRegisters. Do not edit. */
#ifndef J2_UBC_REGS_H
#define J2_UBC_REGS_H

#include <stdint.h>

$body

#define J2_UBC_BAR(n)  ((uint32_t)(n) * UINT32_C(0x10))
#define J2_UBC_BAMR(n) (J2_UBC_BAR(n) + UINT32_C(4))
#define J2_UBC_BDR(n)  (J2_UBC_BAR(n) + UINT32_C(8))
#define J2_UBC_BDMR(n) (J2_UBC_BAR(n) + UINT32_C(12))

#endif
"""
  }
}

/** A successful CPU operand transfer; data is the addressed value replicated across the comparison word. */
case class J2UbcDataAccess() extends Bundle {
  val address: UInt = UInt(32 bits)
  val data: Bits    = Bits(32 bits)
  val size: UInt    = UInt(2 bits) // 0 byte, 1 halfword, 2 word
  val write: Bool   = Bool()
}

/** Raw comparator notifications, not a precise pipeline stop/retirement handshake. */
case class J2UbcMatches(channels: Int) extends Bundle {
  val before: Bits = Bits(channels bits)
  val after: Bits  = Bits(channels bits)
}

/** Reusable independent application or ASE bank. Application BBR occupies the lower halfword. PCB
  * retains before/after selection; the later execution controller owns precise entry.
  */
final class J2Ubc(ase: Boolean) extends Component {
  import J2UbcRegisters._
  val channels: Int = count(ase)
  val io: Io        = new Io
  class Io extends Bundle {
    val bus: Apb4                   = slave(Apb4(Apb4Config(8, 32)))
    val instruction: Flow[UInt]     = slave(Flow(UInt(32 bits)))
    val data: Flow[J2UbcDataAccess] = slave(Flow(J2UbcDataAccess()))
    val observe: Bool               = in Bool ()
    val matches: J2UbcMatches       = out(J2UbcMatches(channels))
    // Look ahead at the offered PC independently of the decision to admit it.
    val beforePc: Bits = out Bits (channels bits)
  }
  private val aligned = io.bus.PADDR(1 downto 0) === 0
  io.bus.PREADY  := True
  io.bus.PSLVERR := io.bus.access && !aligned
  io.bus.PRDATA  := 0
  private def writing(offset: Int): Bool =
    io.bus.fire && io.bus.PWRITE && aligned && io.bus.PADDR === offset
  private def rw(offset: Int, mask: BigInt = BigInt("ffffffff", 16)): Bits = {
    val value = Reg(Bits(32 bits)) init 0
    when(io.bus.PADDR === offset)(io.bus.PRDATA := value)
    when(writing(offset)) {
      for (lane <- 0 until 4) when(io.bus.PSTRB(lane)) {
        value(lane * 8, 8 bits) := io.bus.PWDATA(lane * 8, 8 bits) & B(
          (mask >> (lane * 8)) & 255,
          8 bits
        )
      }
    }
    value
  }
  private val pcb = Reg(Bits(if (ase) 3 bits else 2 bits)) init 0
  for (channel <- 0 until (if (ase) 3 else 2)) {
    val bit            = pcbBit(channel)
    when(io.bus.PADDR === brcr)(io.bus.PRDATA(bit)            := pcb(channel))
    when(writing(brcr) && io.bus.PSTRB(bit / 8))(pcb(channel) := io.bus.PWDATA(bit))
  }
  private val enabled = if (ase) rw(aseEnable, 0x3ff) else null
  for (channel <- 0 until channels) {
    val address     = rw(bar(channel)).asUInt
    val addressMask = if (channel < 3 || !ase) rw(bamr(channel)).asUInt else U(0, 32 bits)
    val instructionAddressMatch = ((io.instruction.payload ^ address) & ~addressMask) === 0
    val pcMatch                 = Bool()
    val dataMatch               = Bool()
    val armed                   = Bool()
    if (channel < 2) {
      val value     = rw(bdr(channel))
      val valueMask = rw(bdmr(channel))
      // CPU C-bus only. CP/DMA selection, I-bus and undocumented fields are reserved.
      val control =
        if (ase) rw(bbr(channel), 0x10ff)
        else (rw(bbr(channel), BigInt(0x30ff) << userBbrShift) >> userBbrShift).resize(32)
      val cpuCycle    = control(6)
      val dataEnabled = control(12)
      pcMatch := io.observe && instructionAddressMatch &&
        cpuCycle && control(4) && control(2) && !dataEnabled
      val lowMask =
        io.data.size.mux(0 -> U(0, 32 bits), 1 -> U(1, 32 bits), default -> U(3, 32 bits))
      val natural      = (io.data.address & lowMask) === 0
      val addressMatch = ((io.data.address ^ address) & ~(addressMask | lowMask)) === 0
      val sizeMatch =
        control(1 downto 0) === 0 || control(1 downto 0).asUInt === io.data.size.resize(3) + 1
      val valueMatch =
        !dataEnabled || (control(1 downto 0) =/= 0 && ((io.data.data ^ value) & ~valueMask) === 0)
      dataMatch := io.observe && io.data.valid && io.data.size <= 2 && natural &&
        cpuCycle && control(5) && Mux(io.data.write, control(3), control(2)) &&
        addressMatch && sizeMatch && valueMatch
      armed := (if (ase) enabled(channel) else !control(13))
    } else {
      pcMatch   := io.observe && instructionAddressMatch
      dataMatch := False
      armed     := enabled(channel)
    }
    val after            = if (channel < 3) pcb(channel) else False
    val instructionMatch = io.instruction.valid && pcMatch
    io.beforePc(channel)       := armed && pcMatch && !after
    io.matches.before(channel) := io.instruction.valid && io.beforePc(channel)
    io.matches.after(channel)  := armed && (dataMatch || (instructionMatch && after))
    val flag   = RegInit(False)
    val bit    = statusBit(ase, channel)
    val offset = if (ase) aseStatus else brcr
    when(io.bus.PADDR === offset)(io.bus.PRDATA(bit) := flag)
    // W0C; simultaneous hardware match wins. Disarming never disables diagnostics.
    when(writing(offset) && io.bus.PSTRB(bit / 8) && !io.bus.PWDATA(bit))(flag := False)
    when(instructionMatch || dataMatch)(flag                                   := True)
  }
}

object GenerateUbcHeader extends App {
  require(args.length == 1, "usage: GenerateUbcHeader <output.h>")
  java.nio.file.Files.write(
    java.nio.file.Paths.get(args(0)),
    J2UbcRegisters.header.getBytes(java.nio.charset.StandardCharsets.UTF_8)
  )
}
