package j2.board

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import scala.sys.process._
import j2.board.atk_s6_pro.J2AtkS6Pro
import j2.board.tang_primer.J2TangPrimerSoc
import j2.board.tang_primer_25k.J2TangPrimer25K
import j2.board.wukong_v1.J2WukongSoc
import j2.board.wukong_v1_quad.J2WukongQuadSoc

class BoardConfigSpec extends munit.FunSuite {
  for (
    (board, config) <- Seq(
      "atk-s6-pro" -> J2AtkS6Pro.config(Map.empty),
      "tang-primer" -> J2TangPrimerSoc.config(Map.empty),
      "tang-primer-25k" -> J2TangPrimer25K.config(Map.empty),
      "tang-primer-udi" -> J2TangPrimerSoc.config(Map.empty),
      "wukong-v1" -> J2WukongSoc.config,
      "wukong-v1-quad" -> J2WukongQuadSoc.config
    )
  )
    test(s"$board firmware header matches the hardware configuration") {
      val settings = Seq[(String, BigInt)](
        "J2_CLOCK_HZ" -> config.clockHz,
        "J2_UART_BAUD" -> config.uartBaud,
        "J2_SCIF_FIFO_DEPTH" -> config.scifFifoDepth,
        "J2_SCIF_BASE" -> config.scifBase,
        "J2_CMT_BASE" -> config.cmtBase,
        "J2_SPI_CONTROL_BASE" -> config.spiControlBase,
        "J2_XIP_CACHE_CONTROL_BASE" -> config.xipCacheControlBase,
        "J2_SRAM_BYTES" -> config.sramBytes,
        "J2_FLASH_OFFSET" -> config.flashOffset,
        "J2_FLASH_BYTES" -> config.flashBytes,
        "J2_XIP_BASE" -> config.xipBase,
        "J2_XIP_BYTES" -> config.xipBytes,
        "J2_MEMORY_BASE" -> config.memoryBase,
        "J2_MEMORY_BYTES" -> config.memoryBytes,
        "J2_INTC_SOURCE_COUNT" -> config.interruptSources.length
      )
      val irqs = config.interruptSources.zipWithIndex.flatMap { case (name, index) =>
        Seq(s"J2_IRQ_$name" -> BigInt(index), s"J2_VECTOR_$name" -> BigInt(64 + index))
      }
      val quad =
        if (board == "wukong-v1-quad")
          Seq[(String, BigInt)](
            "J2_CORE_COUNT" -> J2WukongQuadSoc.coreCount,
            "J2_IPC_BASE" -> J2WukongQuadSoc.ipcBase,
            "J2_CORE_CONTROL_BASE" -> J2WukongQuadSoc.coreControlBase
          )
        else Seq.empty
      val i2c = board match {
        case "atk-s6-pro"                      => Seq("J2_I2C_BASE" -> J2AtkS6Pro.i2cBase)
        case "tang-primer-25k"                 => Seq("J2_I2C_BASE" -> J2TangPrimer25K.i2cBase)
        case "tang-primer" | "tang-primer-udi" => Seq("J2_I2C_BASE" -> J2TangPrimerSoc.i2cBase)
        case _                                 => Seq.empty
      }
      checkHeader(board, settings ++ irqs ++ quad ++ i2c)
    }

  test("Tang Primer 25K selects its board ROM for each byte order") {
    assertEquals(J2TangPrimer25K.config(Map.empty).romHex, "../build/tang-primer-25k/rom/boot.hex")
    val little = Map("J2_ENDIAN" -> "little")
    assertEquals(J2TangPrimer25K.config(little).romHex, "../build/little/tang-primer-25k/rom/boot.hex")
    assertEquals(J2TangPrimer25K.config(little + ("J2_ROM_HEX" -> "custom.hex")).romHex, "custom.hex")
  }

  private def checkHeader(board: String, settings: Seq[(String, BigInt)]): Unit = {
    val assertions = settings
      .map { case (name, expected) =>
        s"""_Static_assert($name == ${expected}ULL, "$name");"""
      }
      .mkString("\n")
    val input = new ByteArrayInputStream(assertions.getBytes(StandardCharsets.UTF_8))
    val compiler = Seq(
      "cc",
      "-std=c11",
      "-fsyntax-only",
      "-x",
      "c",
      "-include",
      s"../fpga/$board/board.h",
      "-"
    )
    assertEquals((compiler #< input).!, 0)
  }

  test("board cache geometry and configurable indexing") {
    val tang   = J2TangPrimerSoc.config(Map.empty)
    val single = J2WukongSoc.config
    val quad   = J2WukongQuadSoc.config
    for (c <- Seq(tang, J2TangPrimer25K.config(Map.empty), quad))
      assertEquals((c.xipCacheBytes, c.xipCacheLineBytes, c.xipCacheWays), (4096, 32, 2))
    assertEquals(
      (single.xipCacheBytes, single.xipCacheLineBytes, single.xipCacheWays),
      (8192, 32, 4)
    )
    val custom = single.copy(xipCacheLineBytes = 64)
    assertEquals(custom.xipCache.sets, 32)
    for (ways <- Seq(0, 3, 128))
      intercept[IllegalArgumentException](custom.copy(xipCacheWays = ways))
    intercept[IllegalArgumentException](custom.copy(flashOffset = 32))
  }

  test("Tang diagnostic clock, PLL and UDI overrides") {
    val env = Map("J2_CLOCK_HZ" -> "24000000", "J2_USE_PLL" -> "0", "J2_UDI_IDCODE" -> "0x94a3200f")
    assertEquals(J2TangPrimerSoc.config(env).clockHz, 24000000)
    assertEquals(J2TangPrimerSoc.config(env).udiIdcode, BigInt(0x94a3200fL))
    assertEquals(J2TangPrimerSoc.config(Map.empty).udiIdcode, BigInt(0x04a3200fL))
    assert(!J2TangPrimerSoc.usePll(env))
    intercept[IllegalArgumentException](J2TangPrimerSoc.usePll(Map("J2_USE_PLL" -> "2")))
  }

  test("validate configurable memory windows, SCIF and interrupt routing") {
    val config = J2WukongSoc.config
    assertEquals(config.copy(sramBytes = 65536).sramBytes, 65536)
    for (size <- Seq(0, 2048, 49152, 0x10000000))
      intercept[IllegalArgumentException](config.copy(sramBytes = size))
    intercept[IllegalArgumentException](config.copy(xipBytes = 0x02000000))
    for (addr <- Seq(-4096L, 0x40001001L, 0x100000000L, 0x40000000L, 0xe0000000L))
      intercept[IllegalArgumentException](config.copy(scifBase = addr))
    intercept[IllegalArgumentException](config.copy(spiControlBase = config.scifBase))
    intercept[IllegalArgumentException](config.copy(xipCacheControlBase = config.cmtBase))
    for (d <- Seq(0, 1, 3, 4, 16, 255))
      assertEquals(config.copy(scifFifoDepth = d).scifFifoDepth, d)
    for (d <- Seq(-1, 256)) intercept[IllegalArgumentException](config.copy(scifFifoDepth = d))
    val sources = (0 until 192).map(i => s"IRQ_$i")
    assertEquals(config.copy(interruptSources = sources).interruptSources.size, 192)
    for (invalid <- Seq(sources :+ "EXTRA", Seq("CMT0", "CMT0"), Seq("bad-name"), Seq("")))
      intercept[IllegalArgumentException](config.copy(interruptSources = invalid))
  }
}
