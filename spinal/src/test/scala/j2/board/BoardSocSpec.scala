package j2.board

import java.nio.file.{Files, Paths}
import scala.sys.process._
import j2.board.tang_primer.J2TangPrimerSoc
import j2.board.tang_primer_25k.{J2TangPrimer25K, J2TangPrimer25KSoc}
import j2.board.wukong_v1.J2WukongSoc
import j2.bus.J2Ahb
import j2.bus.ahb5.Ahb5
import j2.soc.J2SocConfig
import spinal.core._
import spinal.core.sim._
import spinal.lib._
import spinal.lib.io.TriStateArray
import scala.language.postfixOps

class BoardSocSpec extends munit.FunSuite {
  class Probe(board: String, config: J2SocConfig) extends Component {
    setDefinitionName(s"${board.replace('-', '_')}_peripheral_test_${config.sramBytes}")
    val io: Io = new Io
    class Io extends Bundle {
      val memory: Ahb5    = master(J2Ahb.subordinate())
      val uartTx: Bool    = out Bool ()
      val uartRx: Bool    = in Bool ()
      val result: Bits    = out Bits (8 bits)
      val enable: Bits    = out Bits (8 bits)
      val gpioInput: Bits = in Bits (32 bits)
    }
    def connect(
        memory: Ahb5,
        rx: Bool,
        tx: Bool,
        gpio: TriStateArray,
        flash: TriStateArray,
        i2c: Option[TriStateArray] = None
    ): Unit = {
      io.memory <> memory
      rx        := io.uartRx
      io.uartTx := tx
      for (pin <- 0 until gpio.read.getWidth) {
        val bit = if (gpio.read.getWidth == 24 && pin >= 16) pin + 8 else pin
        gpio.read(pin) := io.gpioInput(bit)
      }
      flash.read := 15
      // Resolve open-drain pins against pull-ups on an empty I2C bus.
      i2c.foreach(bus => bus.read := bus.write | ~bus.writeEnable)
      io.result  := gpio.write(7 downto 0)
      io.enable  := gpio.writeEnable(7 downto 0)
    }
    board match {
      case "tang-primer" =>
        val soc = new J2TangPrimerSoc(config)
        connect(soc.io.memory, soc.io.uartRx, soc.io.uartTx, soc.io.gpio, soc.io.spiData, Some(soc.io.i2c))
      case "tang-primer-25k" =>
        val soc = new J2TangPrimer25KSoc(config)
        connect(soc.io.memory, soc.io.uartRx, soc.io.uartTx, soc.io.gpio, soc.io.spiData, Some(soc.io.i2c))
      case "wukong-v1" =>
        val soc = new J2WukongSoc(config)
        connect(soc.io.memory, soc.io.uartRx, soc.io.uartTx, soc.io.gpio, soc.io.spiData)
    }
  }

  for (board <- Seq("tang-primer", "tang-primer-25k", "wukong-v1"); relocate <- Seq(false, true)) {
    test(s"$board boots and services board IRQs with relocated map=$relocate") {
      val prefix = Paths.get("../tools/local/sh-none-elf/bin/sh-none-elf-").toAbsolutePath.toString
      val little = J2SocConfig.littleEndian(sys.env)
      val build  = if (little) "../build/little" else "../build"
      val out    = Paths.get(build, s"direct-soc-test/$board/$relocate").toAbsolutePath.normalize
      Files.createDirectories(out)
      val hex = out.resolve("main.hex")
      val defaults = board match {
        case "tang-primer"     => J2TangPrimerSoc.config(Map.empty).copy(littleEndian = little)
        case "tang-primer-25k" => J2TangPrimer25K.config(Map.empty).copy(littleEndian = little)
        case "wukong-v1"       => J2WukongSoc.config
      }
      val config =
        if (relocate)
          defaults.copy(
            romHex              = hex.toString,
            scifBase            = 0x40006000,
            cmtBase             = 0x40007000,
            spiControlBase      = 0x40008000,
            xipCacheControlBase = 0x40009000,
            sramBytes           = 65536,
            scifFifoDepth       = 16,
            interruptSources =
              Seq("PIO", "SCIF_BRI", "SCIF_RXI", "CMT1", "SCIF_TXI", "CMT0", "SCIF_ERI") ++
                defaults.interruptSources.filter(_.startsWith("I2C_")).reverse
          )
        else defaults.copy(romHex = hex.toString)
      val boardHeader = Paths.get(s"../fpga/$board/board.h").toAbsolutePath.normalize
      val header      = out.resolve("board.h")
      val changes =
        if (relocate)
          Seq(
            "J2_SCIF_BASE" -> config.scifBase,
            "J2_CMT_BASE" -> config.cmtBase,
            "J2_SPI_CONTROL_BASE" -> config.spiControlBase,
            "J2_XIP_CACHE_CONTROL_BASE" -> config.xipCacheControlBase,
            "J2_SCIF_FIFO_DEPTH" -> config.scifFifoDepth,
            "J2_SRAM_BYTES" -> config.sramBytes
          ) ++ config.interruptSources.zipWithIndex.map { case (name, index) =>
            s"J2_IRQ_$name" -> index
          }
        else Seq.empty
      Files.writeString(
        header,
        s"""#include "$boardHeader"
""" +
          changes.map { case (key, value) => s"#undef $key\n#define $key $value\n" }.mkString
      )
      val elf = out.resolve("main.elf").toString
      val bin = out.resolve("main.bin").toString
      assertEquals(
        Seq(
          prefix + "gcc",
          "-m2",
          if (config.littleEndian) "-ml" else "-mb",
          "-Os",
          "-Wall",
          "-Wextra",
          "-Werror",
          "-ffreestanding",
          "-fno-builtin",
          "-nostdlib",
          "-DJ2_UART_RX_IRQ",
          "-I../sw/include",
          s"-I$out",
          "-I../sw/bootrom",
          "-include",
          header.toString,
          "-DJ2_UART_BAUD=125000",
          s"-Wl,--defsym=J2_SRAM_BYTES=${config.sramBytes}",
          "-T",
          "../sw/bootrom/boot.x",
          "../sw/bootrom/test/uart_irq_entry.S",
          "../sw/bootrom/uart.c",
          "../sw/bootrom/test/irq_driver.c",
          "../sw/bootrom/flash.c",
          "../sw/bootrom/test/board_peripherals.c",
          "../sw/xipapp/intc.c",
          "-lgcc",
          "-o",
          elf
        ).!,
        0
      )
      assertEquals(Seq(prefix + "objcopy", "-O", "binary", elf, bin).!, 0)
      assertEquals(Seq("python3", "../tools/gen_verilog_rom.py", bin, hex.toString).!, 0)
      // Each configuration embeds different firmware; compile its memory image afresh.
      val compiled = SimConfig.withVerilator.disableCache
        .withConfig(SpinalConfig(defaultClockDomainFrequency = FixedFrequency(config.clockHz Hz)))
        .compile(new Probe(board, config))
      for (seed <- Seq(1, 2, 3)) compiled.doSim(seed = seed) { dut =>
        dut.io.gpioInput         #= 0
        dut.io.uartRx            #= true
        dut.io.memory.HREADYOUT  #= true
        dut.io.memory.HRESP      #= false
        dut.io.memory.HRDATA     #= 0
        dut.clockDomain.clockSim #= false
        dut.clockDomain.assertReset()
        sleep(1)
        fork {
          while (true) {
            sleep(5); dut.clockDomain.clockSim #= true
            sleep(5); dut.clockDomain.clockSim #= false
          }
        }
        sleep(160)
        dut.clockDomain.deassertReset()
        dut.clockDomain.waitSampling(2)
        var received  = -1
        val bitCycles = ((config.clockHz.toLong + 16L * 125000) / (32L * 125000) * 32).toInt
        fork {
          waitUntil(dut.io.result.toInt == 2)
          dut.clockDomain.waitSampling(bitCycles)
          dut.io.uartRx #= false
          dut.clockDomain.waitSampling(bitCycles)
          for (bit <- 0 until 8) {
            dut.io.uartRx #= ((0x5a >> bit) & 1) != 0
            dut.clockDomain.waitSampling(bitCycles)
          }
          dut.io.uartRx #= true
        }
        fork {
          waitUntil(!dut.io.uartTx.toBoolean)
          sleep(bitCycles * 15L)
          var value = 0
          for (bit <- 0 until 8) {
            if (dut.io.uartTx.toBoolean) value |= 1 << bit
            sleep(bitCycles * 10L)
          }
          assert(dut.io.uartTx.toBoolean, "SCIF stop bit")
          received = value
        }
        fork {
          waitUntil(dut.io.result.toInt == 5)
          dut.io.gpioInput #= (1L << 8) | (1L << 31) | (if (board == "wukong-v1") 0xff0000L else 0L)
          waitUntil(dut.io.result.toInt == 6)
          dut.io.gpioInput #= 0
          waitUntil(dut.io.result.toInt == 7)
          dut.io.gpioInput #= (1L << 8) | (1L << 31)
        }
        var cycles = 0
        while (
          (dut.io.enable.toInt != 255 || (dut.io.result.toInt != 0x77 && dut.io.result.toInt != 0x55)) && cycles < 200000
        ) {
          dut.clockDomain.waitSampling()
          assert(!dut.io.memory.HSEL.toBoolean, "ROM test must not need external memory")
          cycles += 1
        }
        assertEquals(dut.io.enable.toInt, 255, s"$board relocated=$relocate timed out")
        assertEquals(
          dut.io.result.toInt,
          0x77,
          s"$board relocated=$relocate phase=${dut.io.result.toInt} UART=$received"
        )
        dut.clockDomain.waitSampling(bitCycles * 2)
        assertEquals(received, 'R'.toInt)
      }
    }
  }
}
