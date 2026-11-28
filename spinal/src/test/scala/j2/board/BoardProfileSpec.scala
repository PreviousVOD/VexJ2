package j2.board

class BoardProfileSpec extends munit.FunSuite {
  test("both boards share the schema and produce generic SoC memory windows") {
    val tang   = BoardProfile.load("tang-primer", Map.empty)
    val wukong = BoardProfile.load("wukong-v1", Map.empty)
    assertEquals(tang.socConfig("rom.hex").memoryBytes, BigInt(0x800000))
    assertEquals(wukong.socConfig("rom.hex").memoryBytes, BigInt(0x10000000))
    assertEquals(tang.clockHz, 32000000)
    assertEquals(wukong.clockHz, 72000000)
    assertEquals(tang.socConfig("").scifFifoDepth, 4)
    assertEquals(wukong.socConfig("").scifFifoDepth, 4)
  }
  test("XIP cache geometry follows the board profile and defaults for older profiles") {
    val profile  = BoardProfile.load("tang-primer", Map.empty)
    val keys     = Seq("xipCacheBytes", "xipCacheLineBytes", "xipCacheWays")
    val defaults = BoardProfile(profile.values -- keys).socConfig("").xipCache
    assertEquals((defaults.cacheBytes, defaults.lineBytes, defaults.ways), (4096, 32, 2))
    val custom = BoardProfile(profile.values ++ keys.zip(Seq("8192", "64", "4"))).socConfig("")
    val cache  = custom.xipCache
    assertEquals((cache.cacheBytes, cache.lineBytes, cache.ways, cache.sets), (8192, 64, 4, 32))
    assertEquals((cache.baseAddress, cache.rangeBytes), (custom.xipBase, custom.xipBytes))
    for (ways <- Seq(0, 3, 128))
      intercept[IllegalArgumentException](custom.copy(xipCacheWays = ways))
    intercept[IllegalArgumentException](custom.copy(flashOffset = 32))
  }
  test("Tang UDI IDCODE is fixed by the build profile") {
    val board = BoardProfile.load("tang-primer", Map.empty)
    assertEquals(board.socConfig("").udiIdcode, BigInt(0x04a3200fL))
    val custom = BoardProfile.load("tang-primer", Map("J2_UDI_IDCODE" -> "0x94a3200f"))
    assertEquals(custom.socConfig("").udiIdcode, BigInt(0x94a3200fL))
    for (invalid <- Seq(-1L, 0x04a3200eL, 0xffffffffL, 0x100000001L))
      intercept[IllegalArgumentException](j2.core.J2CoreConfig(udiIdcode = invalid))
  }
  test("Tang diagnostic clock overrides cannot leak into Wukong") {
    val env = Map("J2_CLOCK_HZ" -> "24000000", "J2_USE_PLL" -> "0")
    assertEquals(BoardProfile.load("tang-primer", env).clockHz, 24000000)
    assertEquals(BoardProfile.load("wukong-v1", env).clockHz, 72000000)
    assertEquals(BoardProfile.load("tang-primer", Map("J2_USE_PLL" -> "0")).usePll, false)
  }
  test("reject out-of-range flash partitions") {
    for (board <- Seq("tang-primer", "wukong-v1")) {
      val values = BoardProfile.load(board, Map.empty).values
      intercept[IllegalArgumentException](BoardProfile(values.updated("xipBytes", "0x02000000")))
    }
  }
  test("new boards load without a board-name registry or hardware whitelist") {
    val values = BoardProfile.load("wukong-v1", Map.empty).values ++ Map(
      "name" -> "example-board",
      "part" -> "another-fpga",
      "memoryType" -> "psram",
      "memoryBytes" -> "0x02000000",
      "clockHz" -> "40000000",
      "uartBaud" -> "115200",
      "clockHzEnv" -> "EXAMPLE_CLOCK"
    )
    val file = java.nio.file.Files.createTempFile("board-", ".properties")
    try {
      java.nio.file.Files.writeString(file, values.map { case (k, v) => s"$k=$v" }.mkString("\n"))
      val board = BoardProfile.loadPath(file.toString, Map("EXAMPLE_CLOCK" -> "48000000"))
      assertEquals(board.name, "example-board")
      assertEquals(board.clockHz, 48000000)
      assertEquals(board.socConfig("").uartBaud, 115200)
    } finally java.nio.file.Files.delete(file)
  }
  test("SRAM size reaches SoC configuration and rejects invalid sizes or overlaps") {
    val values = BoardProfile.load("wukong-v1", Map.empty).values
    assertEquals(BoardProfile(values.updated("sramBytes", "65536")).socConfig("").sramBytes, 65536)
    for (size <- Seq("0", "2048", "49152", "0x10000000", "0x100000000"))
      intercept[IllegalArgumentException](BoardProfile(values.updated("sramBytes", size)))
  }
  test("boot peripheral addresses reach each SoC configuration") {
    for (board <- Seq("tang-primer", "wukong-v1")) {
      val values = BoardProfile.load(board, Map.empty).values
      val config = BoardProfile(
        values ++ Map(
          "scifBase" -> "0x40006000",
          "cmtBase" -> "0x40007000",
          "spiControlBase" -> "0x40008000",
          "xipCacheControlBase" -> "0x40009000"
        )
      )
        .socConfig("")
      assertEquals(config.scifBase, BigInt(0x40006000L))
      assertEquals(config.cmtBase, BigInt(0x40007000L))
      assertEquals(config.spiControlBase, BigInt(0x40008000L))
      assertEquals(config.xipCacheControlBase, BigInt(0x40009000L))
      assertEquals(
        BoardProfile(values.updated("scifBase", "0x4ffff000")).socConfig("").scifBase,
        BigInt(0x4ffff000L)
      )
      for (
        (key, value) <- Seq(
          "scifBase" -> "-4096",
          "scifBase" -> "0x40006001",
          "cmtBase" -> "0x100000000",
          "cmtBase" -> values("scifBase"),
          "scifBase" -> "0xe0000000",
          "scifBase" -> "0xff001000",
          "scifBase" -> "0x40000000",
          "scifBase" -> "0x50000000",
          "spiControlBase" -> "0x40008001",
          "spiControlBase" -> values("scifBase"),
          "xipCacheControlBase" -> values("spiControlBase"),
          "xipCacheControlBase" -> "0xe0000000"
        )
      )
        intercept[IllegalArgumentException](BoardProfile(values.updated(key, value)))
    }
  }
  test("board interrupt maps preserve order and reject invalid source definitions") {
    val values  = BoardProfile.load("tang-primer", Map.empty).values
    val sources = Seq("SCIF_RXI", "CMT0", "EXTRA")
    assertEquals(
      BoardProfile(values.updated("interruptSources", sources.mkString(",")))
        .socConfig("")
        .interruptSources,
      sources
    )
    assertEquals(
      BoardProfile(values.updated("interruptSources", "")).socConfig("").interruptSources.size,
      0
    )
    assertEquals(
      BoardProfile(
        values.updated("interruptSources", (0 until 192).map(i => s"IRQ_$i").mkString(","))
      )
        .socConfig("")
        .interruptSources
        .size,
      192
    )
    for (
      sources <- Seq(
        "CMT0,CMT0",
        "bad-name",
        "CMT0,",
        (0 until 193).map(i => s"IRQ_$i").mkString(",")
      )
    )
      intercept[IllegalArgumentException](BoardProfile(values.updated("interruptSources", sources)))
  }

  test("SCIF FIFO depth is configurable, including holding-register mode") {
    val values = BoardProfile.load("tang-primer", Map.empty).values
    for (depth <- Seq(0, 1, 3, 4, 16, 255))
      assertEquals(
        BoardProfile(values.updated("scifFifoDepth", depth.toString)).socConfig("").scifFifoDepth,
        depth
      )
    for (depth <- Seq("-1", "256", "0x100000000"))
      intercept[IllegalArgumentException](BoardProfile(values.updated("scifFifoDepth", depth)))
  }

}
