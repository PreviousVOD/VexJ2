package j2.periph

import j2.bus.J2Apb
import spinal.core._
import spinal.lib._

/** Shared APB mailbox with one receive FIFO per core. Consumer ownership is a software contract. */
final class J2Mailbox(val coreCount: Int = 4, val fifoDepth: Int = 4) extends Component {
  require(coreCount >= 1 && coreCount <= 32, "mailbox supports 1–32 cores")
  require(fifoDepth >= 1 && fifoDepth <= 15, "mailbox count field supports depths 1–15")

  val io = new Bundle {
    val bus       = slave(J2Apb())
    val interrupt = out Bits (coreCount bits)
  }
  // Never wait for space: the consumer needs this same shared bus to drain the FIFO.
  // Invalid/partial accesses are harmless; an overflowing word write records data loss in SR.
  io.bus.PREADY  := True
  io.bus.PSLVERR := False
  io.bus.PRDATA  := 0

  private val banks = (0 until coreCount).map { core =>
    new Area {
      val selected      = io.bus.PADDR(11 downto 4) === core
      val offset        = io.bus.PADDR(3 downto 0)
      val enabled       = RegInit(False)
      val watermark     = Reg(UInt(4 bits)) init 0
      val count         = Reg(UInt(4 bits)) init 0
      val pending       = RegInit(False)
      val overrun       = RegInit(False)
      val newest        = Reg(Bits(32 bits)) init 0
      val words         = Vec.fill(fifoDepth)(Reg(Bits(32 bits)))
      val head          = Reg(UInt(log2Up(fifoDepth).max(1) bits)) init 0
      val tail          = Reg(UInt(log2Up(fifoDepth).max(1) bits)) init 0
      val empty         = count === 0
      val full          = count === fifoDepth
      val access        = io.bus.fire && selected
      val write         = access && io.bus.PWRITE
      val wordWrite     = write && offset === MailboxRegisters.wdata && io.bus.PSTRB.andR
      val push          = wordWrite && !full
      val pop           = access && !io.bus.PWRITE && offset === MailboxRegisters.rdata && !empty
      val crWrite       = write && offset === MailboxRegisters.cr && io.bus.PSTRB(0)
      val srWrite       = write && offset === MailboxRegisters.sr && io.bus.PSTRB(0)
      val nextCount     = UInt(4 bits)
      val nextWatermark = UInt(4 bits)
      nextCount     := count
      nextWatermark := watermark
      when(push)(nextCount := count + 1)
      when(pop)(nextCount  := count - 1)
      when(crWrite) {
        enabled       := io.bus.PWDATA(0)
        nextWatermark := io.bus.PWDATA(7 downto 4).asUInt
      }
      count     := nextCount
      watermark := nextWatermark
      pending   := (nextCount > nextWatermark) || (pending && !(srWrite && io.bus.PWDATA(0)))
      // Overrun records a dropped word, not just a full queue. It clears independently of IF.
      overrun            := (wordWrite && full) || (overrun && !(srWrite && io.bus.PWDATA(1)))
      io.interrupt(core) := enabled && pending

      when(push) {
        newest := io.bus.PWDATA
        if (fifoDepth == 1) {
          words(0) := io.bus.PWDATA
        } else {
          words(tail) := io.bus.PWDATA
        }
        when(tail === fifoDepth - 1)(tail := 0).otherwise(tail := tail + 1)
      }
      when(pop) {
        when(head === fifoDepth - 1)(head := 0).otherwise(head := head + 1)
      }
      when(selected) {
        switch(offset) {
          is(MailboxRegisters.cr) {
            io.bus.PRDATA(0)            := enabled
            io.bus.PRDATA(7 downto 4)   := watermark.asBits
            io.bus.PRDATA(31 downto 27) := B(fifoDepth, 5 bits)
          }
          is(MailboxRegisters.sr) {
            io.bus.PRDATA(0)          := pending
            io.bus.PRDATA(1)          := overrun
            io.bus.PRDATA(7 downto 4) := count.asBits
          }
          is(MailboxRegisters.wdata) {
            when(!empty)(io.bus.PRDATA := newest)
          }
          is(MailboxRegisters.rdata) {
            when(!empty) {
              if (fifoDepth == 1) {
                io.bus.PRDATA := words(0)
              } else {
                io.bus.PRDATA := words(head)
              }
            }
          }
        }
      }
    }
  }
}

object MailboxRegisters {
  val stride = 0x10
  val cr     = 0x0
  val sr     = 0x4
  val wdata  = 0x8
  val rdata  = 0xc

  def registerHeader: String = {
    val definitions = Seq(
      "J2_MAILBOX_STRIDE" -> stride,
      "J2_MAILBOX_CR_OFFSET" -> cr,
      "J2_MAILBOX_SR_OFFSET" -> sr,
      "J2_MAILBOX_WDATA_OFFSET" -> wdata,
      "J2_MAILBOX_RDATA_OFFSET" -> rdata,
      "J2_MAILBOX_IE" -> 1,
      "J2_MAILBOX_IF" -> 1,
      "J2_MAILBOX_OVERRUN" -> 2,
      "J2_MAILBOX_WATERMARK_SHIFT" -> 4,
      "J2_MAILBOX_WATERMARK_MASK" -> 0xf0,
      "J2_MAILBOX_COUNT_SHIFT" -> 4,
      "J2_MAILBOX_COUNT_MASK" -> 0xf0,
      "J2_MAILBOX_DEPTH_SHIFT" -> 27,
      "J2_MAILBOX_DEPTH_MASK" -> 0xf8000000
    )
    val width = definitions.map(_._1.length).max
    val constants = definitions
      .map { case (name, value) =>
        s"#define ${name.padTo(width, ' ')} UINT32_C(0x${value.toHexString})"
      }
      .mkString("\n")
    s"""/* Generated from MailboxRegisters. Do not edit. */
#ifndef J2_MAILBOX_REGS_H
#define J2_MAILBOX_REGS_H

#include <stdint.h>

$constants

#endif
"""
  }
}
