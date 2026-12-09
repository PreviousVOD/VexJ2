package j2.vendor.xilinx

import j2.memory.MemoryBackend
import spinal.core._
import spinal.core.internals._
import scala.language.postfixOps

/** XST infers the board ROMs and main SRAM. Map the 1 KiB ASE banks explicitly
  * because XST implements their independently enabled read and write ports in LUTs.
  */
case object Spartan6MemoryBackend extends MemoryBackend {
  override def configure(config: SpinalConfig): SpinalConfig = {
    config.memBlackBoxers += new PhaseMemBlackboxing {
      override def doBlackboxing(pc: PhaseContext, topo: MemTopology): Unit = {
        val mem = topo.mem
        if (mem.technology != ramBlock || topo.readsAsync.nonEmpty) return
        if (topo.writes.isEmpty && topo.readWriteSync.isEmpty) {
          mem.addAttribute("rom_style", "block")
          return
        }
        mem.addAttribute("ram_style", "block")
        if (mem.wordCount != 1024 || mem.width != 8) return
        if (topo.portCount != 2 || topo.writes.size != 1 || topo.readsSync.size != 1) return

        val write = topo.writes.head
        val read  = topo.readsSync.head
        if (write.mask != null || write.getWidth != 8 || read.getWidth != 8) return
        if (read.readUnderWrite != dontCare) return
        if (write.clockDomain.config.clockEdge != RISING || read.clockDomain.config.clockEdge != RISING) return

        mem.component.rework {
          val bank = new Spartan6ByteRam
          bank.setName(mem.getName())
          // INIT_00 bit 0 is the low bit of address zero. Omitted chunks power up zero.
          if (mem.initialContent != null) {
            for ((words, index) <- mem.initialContent.grouped(32).zipWithIndex) {
              val init = words.reverseIterator.foldLeft(BigInt(0))((acc, byte) => (acc << 8) | byte)
              if (init != 0) bank.addGeneric(f"INIT_$index%02X", B(init, 256 bits))
            }
          }

          val writeAddress = UInt(10 bits)
          val readAddress  = UInt(10 bits)
          val writeData    = Bits(8 bits)
          val writeEnable  = Bool()
          val readEnable   = Bool()
          writeAddress.assignFrom(write.address)
          readAddress.assignFrom(read.address)
          writeData.assignFrom(write.data)
          writeEnable.assignFrom(write.writeEnable)
          readEnable.assignFrom(read.readEnable)

          // In 9-bit mode address bits 12:3 select a byte. The parity bit is unused.
          bank.ADDRAWRADDR := writeAddress ## B"000"
          bank.ADDRBRDADDR := readAddress ## B"000"
          bank.CLKAWRCLK   := write.clockDomain.readClockWire
          bank.CLKBRDCLK   := read.clockDomain.readClockWire
          bank.ENAWREN     := writeEnable && write.clockDomain.isClockEnableActive
          bank.ENBRDEN     := readEnable && read.clockDomain.isClockEnableActive
          bank.DIADI       := writeData.resize(16)
          bank.DIBDI       := 0
          bank.DIPADIP     := 0
          bank.DIPBDIP     := 0
          bank.WEAWEL      := B"11"
          bank.WEBWEU      := 0
          bank.REGCEA      := False
          bank.REGCEBREGCE := False
          bank.RSTA        := False
          bank.RSTBRST     := False
          wrapConsumers(topo, read, bank.DOBDO(7 downto 0))
          removeMem(mem)
        }
      }
    }
    config
  }
}

private final class Spartan6ByteRam extends BlackBox {
  setDefinitionName("RAMB8BWER")
  addGeneric("RAM_MODE", "TDP")
  addGeneric("DATA_WIDTH_A", 9)
  addGeneric("DATA_WIDTH_B", 9)
  addGeneric("DOA_REG", 0)
  addGeneric("DOB_REG", 0)
  val ADDRAWRADDR: Bits = in Bits (13 bits)
  val ADDRBRDADDR: Bits = in Bits (13 bits)
  val CLKAWRCLK: Bool   = in Bool ()
  val CLKBRDCLK: Bool   = in Bool ()
  val ENAWREN: Bool     = in Bool ()
  val ENBRDEN: Bool     = in Bool ()
  val DIADI: Bits       = in Bits (16 bits)
  val DIBDI: Bits       = in Bits (16 bits)
  val DIPADIP: Bits     = in Bits (2 bits)
  val DIPBDIP: Bits     = in Bits (2 bits)
  val WEAWEL: Bits      = in Bits (2 bits)
  val WEBWEU: Bits      = in Bits (2 bits)
  val REGCEA: Bool      = in Bool ()
  val REGCEBREGCE: Bool = in Bool ()
  val RSTA: Bool        = in Bool ()
  val RSTBRST: Bool     = in Bool ()
  val DOBDO: Bits       = out Bits (16 bits)
}
