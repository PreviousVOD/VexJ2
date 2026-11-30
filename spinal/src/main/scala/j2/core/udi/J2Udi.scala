package j2.core.udi

import j2.bus.J2Apb
import j2.bus.apb._
import spinal.core._
import spinal.lib._
import scala.language.postfixOps

final class J2AseAccess extends Bundle {
  val offset: UInt = UInt(12 bits)
  val write: Bool  = Bool()
  val data: Bits   = Bits(32 bits)
}
final class J2AseContextWrite extends Bundle {
  val offset: UInt = UInt(8 bits)
  val data: Bits   = Bits(32 bits)
}
final class J2AseResponse extends Bundle {
  val data: Bits  = Bits(32 bits)
  val error: Bool = Bool()
}

/** Transport and loader survive CPU reset. The loader and context sequencer share a RAM-local APB4
  * port.
  */
final class J2Udi(idcode: BigInt) extends Component {
  val io: Io = new Io
  class Io extends Bundle {
    val pins: J2UdiPins                       = slave(J2UdiPins())
    val aseMemory: Apb4                       = master(J2Apb())
    val registers: Apb4                       = slave(Apb4(Apb4Config(8, 32)))
    val resetHold: Bool                       = out Bool ()
    val pending: Bool                         = out Bool ()
    val imageValid: Bool                      = out Bool ()
    val accepted: Bool                        = in Bool ()
    val mode: Bool                            = in Bool ()
    val entering: Bool                        = in Bool ()
    val coreReset: Bool                       = in Bool ()
    val error: Bool                           = in Bool ()
    val savedPc: UInt                         = in UInt (32 bits)
    val savedSr: UInt                         = in UInt (32 bits)
    val savedSp: UInt                         = in UInt (32 bits)
    val access: Stream[J2AseAccess]           = slave(Stream(new J2AseAccess))
    val response: Flow[J2AseResponse]         = master(Flow(new J2AseResponse))
    val contextWrite: Flow[J2AseContextWrite] = master(Flow(new J2AseContextWrite))
  }
  val tap: J2UdiTap = new J2UdiTap(idcode)
  tap.io.pins <> io.pins
  val held: Bool               = RegInit(False)
  val pending: Bool            = RegInit(False)
  val image: Bool              = RegInit(False)
  val error: Bool              = RegInit(False)
  val header: Bool             = RegInit(False)
  val loading: Bool            = RegInit(False)
  val cursor: UInt             = Reg(UInt(12 bits)) init 0
  val last: UInt               = Reg(UInt(12 bits)) init 0
  val sddr: Bits               = Reg(Bits(32 bits)) init 0
  val hostOwns: Bool           = RegInit(False)
  val active: Bool             = RegInit(False)
  val sent: Bool               = RegInit(False)
  val transaction: J2AseAccess = Reg(new J2AseAccess)
  val loaderCycle: Bool        = RegInit(False)
  val status: Bits             = B(0, 32 bits)
  status(0)     := image; status(1)             := held; status(2) := io.mode
  status(3)     := pending; status(4)           := error || io.error
  status(5)     := loading || header; status(6) := io.coreReset
  status(7)     := io.entering
  io.imageValid := image
  io.resetHold  := held; io.pending             := pending
  tap.io.status := status
  val loadMode: Bool = tap.io.instruction(15 downto 12) === 5
  tap.io.loaderHeader  := loadMode && header
  tap.io.transferReady := Mux(loadMode, !active && (header || loading), hostOwns)
  tap.io.data          := sddr
  when(io.accepted)(pending := False)
  when(tap.io.command.valid) {
    switch(tap.io.command.payload(15 downto 12)) {
      is(5) {
        when(!io.mode && !io.entering && !pending && !active) {
          header := True; loading := False; image := False; error := False
        } otherwise { error := True }
      }
      is(6)(held := False)
      is(7) { held := True; pending := False; hostOwns := False }
      is(8, 12) {
        when(image && !loading && !header && !io.mode)(pending := True)
          .elsewhen(!io.mode)(error := True)
      }
    }
  }
  io.access.ready           := !active && !loading && !header
  io.response.valid         := io.aseMemory.fire && !loaderCycle
  io.response.payload.data  := io.aseMemory.PRDATA
  io.response.payload.error := io.aseMemory.PSLVERR
  when(io.access.fire) {
    transaction := io.access.payload
    active      := True; sent := False; loaderCycle := False
  }
  when(tap.io.received.valid) {
    when(loadMode) {
      when(header) {
        val first = tap.io.received.payload(31 downto 16).asUInt
        val end   = tap.io.received.payload(15 downto 0).asUInt
        header := False
        // A single contiguous image must cover the entry stubs and hardware R0 slot.
        when(first === 0 && end >= 0x40 && end <= 0xffc && end(1 downto 0) === 0) {
          cursor := 0; last := end.resized; loading := True
        } otherwise { error := True }
      } elsewhen (loading && !active) {
        transaction.offset := cursor
        // Scan payload places the first image byte in bits 31:24.
        transaction.data   := tap.io.received.payload.subdivideIn(8 bits).reverse.asBits()
        transaction.write  := True
        loaderCycle        := True
        active             := True; sent := False
      }
    } elsewhen (hostOwns) {
      sddr := tap.io.received.payload; hostOwns := False
    }
  }
  io.aseMemory.PSEL(0) := active
  io.aseMemory.PENABLE := sent
  io.aseMemory.PADDR   := transaction.offset
  io.aseMemory.PWRITE  := transaction.write
  io.aseMemory.PWDATA  := transaction.data
  io.aseMemory.PSTRB   := Mux(transaction.write, B"1111", B"0000")
  io.aseMemory.PPROT   := B"001"
  when(active && !sent)(sent := True)
  when(io.aseMemory.fire) {
    active := False; sent := False
    when(loaderCycle) {
      when(io.aseMemory.PSLVERR) { loading := False; error := True }
        .elsewhen(loading) {
          when(cursor === last) { loading := False; image := True }
            .otherwise(cursor := cursor + 4)
        }
    }
  }
  // TAP reset aborts partial uploads, but never discards a completed image or sddr.
  when(tap.io.reset) { header := False; loading := False }
  val apb: Apb4 = io.registers
  apb.PREADY                     := True; apb.PSLVERR := False; apb.PRDATA := 0
  io.contextWrite.valid          := False
  io.contextWrite.payload.offset := apb.PADDR
  io.contextWrite.payload.data   := apb.PWDATA
  switch(apb.PADDR) {
    is(0)(apb.PRDATA  := tap.io.instruction.resize(32))
    is(4)(apb.PRDATA  := hostOwns.asBits.resize(32))
    is(8)(apb.PRDATA  := sddr)
    is(12)(apb.PRDATA := status)
    is(16)(apb.PRDATA := io.savedPc.asBits)
    is(20)(apb.PRDATA := io.savedSr.asBits)
    is(24)(apb.PRDATA := io.savedSp.asBits)
  }
  when(apb.fire && apb.PWRITE) {
    when(apb.PSTRB === 15) {
      switch(apb.PADDR) {
        is(4)(when(!hostOwns && apb.PWDATA(0))(hostOwns := True))
        is(8)(when(!hostOwns)(sddr := apb.PWDATA))
        is(12)(when(apb.PWDATA(4))(error := False))
        is(16, 20, 24) {
          io.contextWrite.valid := io.mode
        }
      }
    } otherwise { apb.PSLVERR := True }
  }
}
