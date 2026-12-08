package j2.board

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import scala.sys.process._
import j2.board.atk_s6_pro.J2AtkS6ProSoc
import j2.board.tang_primer.J2TangPrimerSoc
import j2.board.tang_primer_25k.J2TangPrimer25KSoc
import j2.board.wukong_v1.J2WukongSoc
import j2.board.wukong_v1_quad.J2WukongQuadSoc
import j2.bus.J2ReadCacheConfig

/** Compile the software-visible map against the actual board SoC constants. */
class BoardFirmwareSpec extends munit.FunSuite {
  private def checkBoard(
      board: String,
      clock: Int,
      sram: Int,
      memory: BigInt,
      capacity: BigInt,
      cache: J2ReadCacheConfig,
      offset: BigInt,
      fifo: Int,
      uart: BigInt,
      timer: BigInt,
      spi: BigInt,
      cacheControl: BigInt,
      irqs: Seq[String],
      extra: (String, BigInt)*
  ): Unit = {
    val settings = Seq[(String, BigInt)](
      "J2_CLOCK_HZ" -> clock,
      "J2_SRAM_BYTES" -> sram,
      "J2_MEMORY_BASE" -> memory,
      "J2_MEMORY_BYTES" -> capacity,
      "J2_XIP_BASE" -> cache.baseAddress,
      "J2_XIP_BYTES" -> cache.rangeBytes,
      "J2_FLASH_OFFSET" -> offset,
      "J2_SCIF_FIFO_DEPTH" -> fifo,
      "J2_SCIF_BASE" -> uart,
      "J2_CMT_BASE" -> timer,
      "J2_SPI_CONTROL_BASE" -> spi,
      "J2_XIP_CACHE_CONTROL_BASE" -> cacheControl,
      "J2_INTC_SOURCE_COUNT" -> irqs.size
    )
    val vectors = irqs.zipWithIndex.flatMap { case (name, index) =>
      Seq(s"J2_IRQ_$name" -> BigInt(index), s"J2_VECTOR_$name" -> BigInt(64 + index))
    }
    checkHeader(board, settings ++ vectors ++ extra)
  }

  for (board <- Seq("tang-primer", "tang-primer-udi")) test(s"$board firmware map") {
    import J2TangPrimerSoc._
    checkBoard(
      board,
      clockHz,
      sramBytes,
      memoryBase,
      memoryBytes,
      xipCache,
      flashOffset,
      scifFifoDepth,
      scifBase,
      cmtBase,
      spiControlBase,
      xipCacheControlBase,
      interruptSources,
      "J2_I2C_BASE" -> i2cBase
    )
  }

  test("tang-primer-25k firmware map") {
    import J2TangPrimer25KSoc._
    checkBoard(
      "tang-primer-25k",
      clockHz,
      sramBytes,
      memoryBase,
      memoryBytes,
      xipCache,
      flashOffset,
      scifFifoDepth,
      scifBase,
      cmtBase,
      spiControlBase,
      xipCacheControlBase,
      interruptSources,
      "J2_I2C_BASE" -> i2cBase
    )
  }

  test("atk-s6-pro firmware map") {
    import J2AtkS6ProSoc._
    checkBoard(
      "atk-s6-pro",
      clockHz,
      sramBytes,
      memoryBase,
      memoryBytes,
      xipCache,
      flashOffset,
      scifFifoDepth,
      scifBase,
      cmtBase,
      spiControlBase,
      xipCacheControlBase,
      interruptSources,
      "J2_I2C_BASE" -> i2cBase
    )
  }

  test("wukong-v1 firmware map") {
    import J2WukongSoc._
    checkBoard(
      "wukong-v1",
      clockHz,
      sramBytes,
      memoryBase,
      memoryBytes,
      xipCache,
      flashOffset,
      scifFifoDepth,
      scifBase,
      cmtBase,
      spiControlBase,
      xipCacheControlBase,
      interruptSources
    )
  }

  test("wukong-v1-quad firmware map") {
    import J2WukongQuadSoc._
    checkBoard(
      "wukong-v1-quad",
      clockHz,
      sramBytes,
      memoryBase,
      memoryBytes,
      xipCache,
      flashOffset,
      scifFifoDepth,
      scifBase,
      cmtBase,
      spiControlBase,
      xipCacheControlBase,
      interruptSources,
      "J2_CORE_COUNT" -> BigInt(coreCount),
      "J2_IPC_BASE" -> ipcBase,
      "J2_CORE_CONTROL_BASE" -> coreControlBase
    )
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
}
