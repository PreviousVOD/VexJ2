package j2.board

import java.nio.file.{Files, Paths}
import scala.sys.process._
import scala.concurrent.duration._
import j2.board.wukong_v1.{J2AhbDdrBridge, J2MigPort}
import j2.board.wukong_v1_quad.J2WukongQuadSoc
import j2.Generate
import spinal.core._
import spinal.core.sim._
import spinal.lib._
import scala.language.postfixOps

class WukongQuadSpec extends munit.FunSuite {
  override val munitTimeout: FiniteDuration = 10.minutes
  private val build = if (Generate.littleEndian) "../build/little" else "../build"
  class Probe(
      romHex: String,
      littleEndian: Boolean = Generate.littleEndian,
      mixedEndian: Boolean = false
  ) extends Component {
    val io: Io = new Io
    class Io extends Bundle {
      val clock: Bool       = in Bool ()
      val memoryClock: Bool = in Bool ()
      val reset: Bool       = in Bool ()
      val native: J2MigPort = master(J2MigPort())
      val result: Bits      = out Bits (8 bits)
      val uartTx: Bool      = out Bool ()
      val enables: Bits     = out Bits (8 bits)
      val requests: Bits    = out Bits (8 bits)
      val ids: Vec[UInt]    = out Vec (UInt(4 bits), 8)
    }
    val busDomain: ClockDomain =
      ClockDomain(io.clock, io.reset, frequency = FixedFrequency(J2WukongQuadSoc.clockHz Hz))
    val memoryDomain: ClockDomain =
      ClockDomain(io.memoryClock, io.reset, frequency = FixedFrequency(83333333 Hz))
    val soc: J2WukongQuadSoc = busDomain(new J2WukongQuadSoc(romHex, littleEndian))
    if (mixedEndian) soc.rework {
      soc.cpus(1).io.littleEndian.allowOverride() := True
    }
    soc.io.uartRx       := True
    soc.io.gpio.read    := 0
    soc.io.spiData.read := 15
    io.result           := soc.io.gpio.write(7 downto 0)
    io.uartTx           := soc.io.uartTx
    io.enables          := soc.io.gpio.writeEnable(7 downto 0)
    val bridge: J2AhbDdrBridge =
      new J2AhbDdrBridge(
        busDomain,
        memoryDomain,
        J2WukongQuadSoc.memoryBase,
        J2WukongQuadSoc.memoryBytes
      )
    bridge.io.bus <> soc.io.memory
    bridge.io.native <> io.native
    bridge.io.calibrated := !io.reset
    for (
      (cpu, core) <- soc.cpus.zipWithIndex;
      (bus, port) <- Seq(cpu.io.ibus, cpu.io.dbus).zipWithIndex
    ) {
      io.requests(core * 2 + port) := bus.address.HTRANS.pull()(1)
      io.ids(core * 2 + port)      := bus.address.HMASTER.pull()
    }
  }

  test(
    "four CPUs boot, observe shared IRQs with private enables, contend on TAS, and reset independently"
  ) {
    val out = Paths.get(build, "quad-boot-test").toAbsolutePath.normalize
    Files.createDirectories(out)
    val prefix = Paths.get("../tools/local/sh-none-elf/bin/sh-none-elf-").toAbsolutePath.toString
    val elf    = out.resolve("main.elf").toString
    val bin    = out.resolve("main.bin").toString
    val hex    = out.resolve("main.hex").toString
    assertEquals(
      Seq(
        prefix + "gcc",
        "-m2",
        if (Generate.littleEndian) "-ml" else "-mb",
        "-Os",
        "-Wall",
        "-Wextra",
        "-Werror",
        "-ffreestanding",
        "-fno-builtin",
        "-nostdlib",
        "-I../sw/include",
        "-I../fpga/wukong-v1-quad",
        "-include",
        "../fpga/wukong-v1-quad/board.h",
        "-Wl,--defsym=J2_SRAM_BYTES=32768",
        "-T",
        "../sw/bootrom/boot.x",
        "../sw/bootrom/entry.S",
        "../sw/tests/quad_boot.c",
        "-lgcc",
        "-o",
        elf
      ).!,
      0
    )
    assertEquals(Seq(prefix + "objcopy", "-O", "binary", elf, bin).!, 0)
    assertEquals(Seq("python3", "../tools/gen_verilog_rom.py", bin, hex).!, 0)
    val compiled =
      SimConfig.withVerilator.disableCache.compile(new Probe(hex))
    for (seed <- Seq(1, 2, 3)) compiled.doSim(seed = seed) { dut =>
      dut.io.clock       #= false
      dut.io.memoryClock #= false
      dut.io.reset       #= true
      // 64 MHz : 250/3 MHz, using exact integer simulation periods.
      fork(while (true) { sleep(125); dut.io.clock #= !dut.io.clock.toBoolean })
      fork {
        sleep(1); while (true) { sleep(96); dut.io.memoryClock #= !dut.io.memoryClock.toBoolean }
      }
      val memory = new MigModel(dut.io.native, dut.memoryDomain, seed)
      memory.start()
      sleep(2501)
      dut.io.reset #= false
      var cycles    = 0
      var seenPorts = 0
      while (dut.io.result.toInt != 0x55 && dut.io.result.toInt < 0xe0 && cycles < 800000) {
        dut.busDomain.waitSampling()
        val requests = dut.io.requests.toInt
        seenPorts |= requests
        for (port <- 0 until 8 if (requests & (1 << port)) != 0)
          assertEquals(dut.io.ids(port).toInt, port, "core manager identity changed")
        if (dut.io.enables.toInt == 0) {
          assertEquals(requests & 0xfc, 0, "workers must remain idle before CPU0 release")
        }
        cycles += 1
      }
      assertEquals(dut.io.result.toInt, 0x55, s"quad firmware failed/timeout after $cycles cycles")
      assertEquals(seenPorts, 255)
      assertEquals(
        memory.word(0x100),
        if (Generate.littleEndian) 64L else 0x40000000L,
        "DDR counter must include all four CPUs"
      )
      assert(memory.readCommands > 100 && memory.writeCommands > 64)
      println(s"Quad seed=$seed PASS cycles=$cycles DDR commands=${memory.commands}")
    }
  }

  test("BE primary and LE worker exchange DDR bytes and numeric mailboxes across local reset") {
    val out  = Files.createTempDirectory("j2-mixed-rom-")
    val tool = Paths.get("../tools/local/sh-none-elf/bin/sh-none-elf-").toAbsolutePath.toString
    val rom  = new Array[Byte](8192)
    for ((mode, base, stack) <- Seq(("-mb", 0, "0xfffc"), ("-ml", 4096, "0xeffc"))) {
      val elf = out.resolve(s"core-$base.elf").toString
      val bin = out.resolve(s"core-$base.bin")
      assertEquals(
        Seq(
          tool + "gcc",
          "-m2",
          mode,
          "-Os",
          "-ffreestanding",
          "-nostdlib",
          "-I../sw/include",
          "-include",
          "../fpga/wukong-v1-quad/board.h",
          s"-DJ2_TEST_STACK=\"$stack\"",
          f"-Wl,--section-start=.vectors=0x$base%x",
          f"-Wl,-Ttext=0x${base + 8}%x",
          "-Wl,-e,_mixed_entry",
          "../sw/tests/quad_mixed_endian.c",
          "-o",
          elf
        ).!,
        0
      )
      assertEquals(
        Seq(tool + "objcopy", "-O", "binary", "-j", ".text", "-j", ".vectors", elf, bin.toString).!,
        0
      )
      val bytes = Files.readAllBytes(bin)
      assert(bytes.length <= 4096)
      Array.copy(bytes, 0, rom, base, bytes.length)
    }
    val bin = out.resolve("rom.bin")
    val hex = out.resolve("rom.hex")
    Files.write(bin, rom)
    assertEquals(Seq("python3", "../tools/gen_verilog_rom.py", bin.toString, hex.toString).!, 0)
    SimConfig.withVerilator
      .compile(new Probe(hex.toString, littleEndian = false, mixedEndian = true))
      .doSim { dut =>
        dut.io.clock #= false; dut.io.memoryClock #= false; dut.io.reset #= true
        fork(while (true) { sleep(125); dut.io.clock #= !dut.io.clock.toBoolean })
        fork(while (true) { sleep(96); dut.io.memoryClock #= !dut.io.memoryClock.toBoolean })
        val memory = new MigModel(dut.io.native, dut.memoryDomain, 1)
        memory.start()
        sleep(2501); dut.io.reset #= false
        var cycles = 0
        while (dut.io.result.toInt < 0x55 && cycles < 100000) {
          dut.busDomain.waitSampling()
          cycles += 1
        }
        assertEquals(dut.io.result.toInt, 0x55)
        assertEquals(
          (0 until 9).map(i => memory.bytes.getOrElse(i.toLong, 0)).toList,
          List(0x11, 0x22, 0x33, 0x44, 4, 3, 2, 1, 0x80)
        )
      }
  }

  test("CoreMark runs on CPU1-3 and CPU0 collects every context CRC") {
    val prefix = Paths.get("../tools/local/sh-none-elf/bin/sh-none-elf-").toAbsolutePath.toString
    assertEquals(
      Seq(
        "make",
        "-C",
        "../sw/coremark",
        "BOARD=wukong-v1-quad",
        "QUAD=1",
        "ITERATIONS=1",
        "UART_BAUD=1000000",
        s"J2_CLOCK_HZ=${J2WukongQuadSoc.clockHz}",
        s"CROSS=$prefix",
        "sim"
      ).!,
      0
    )
    val out =
      Paths.get(
        s"$build/sw/coremark-sim/wukong-v1-quad/${J2WukongQuadSoc.clockHz}/performance-1-quad-uart1000000"
      )
    val hex = out.resolve("main.hex").toString
    assertEquals(
      Seq("python3", "../tools/gen_verilog_rom.py", out.resolve("main.bin").toString, hex).!,
      0
    )
    SimConfig.withVerilator.compile(new Probe(hex)).doSim { dut =>
      dut.io.clock       #= false
      dut.io.memoryClock #= false
      dut.io.reset       #= true
      fork(while (true) { sleep(125); dut.io.clock #= !dut.io.clock.toBoolean })
      // This ROM/SRAM regression never accesses DDR; avoid scheduling a native
      // DDR traffic model or UI clock during millions of benchmark cycles.
      dut.io.native.ready      #= true
      dut.io.native.writeReady #= true
      dut.io.native.readValid  #= false
      dut.io.native.readEnd    #= true
      dut.io.native.readData   #= 0
      val received    = new StringBuilder
      val uartBitTime = 250L * J2WukongQuadSoc.clockHz / 1000000
      fork {
        waitUntil(!dut.io.reset.toBoolean)
        while (true) {
          waitUntil(!dut.io.uartTx.toBoolean)
          sleep(uartBitTime + uartBitTime / 2)
          var value = 0
          for (bit <- 0 until 8) {
            if (dut.io.uartTx.toBoolean) { value |= 1 << bit }
            sleep(uartBitTime)
          }
          assert(dut.io.uartTx.toBoolean, "UART stop bit")
          received.append(value.toChar)
          if (value == 10) { println(received.toString.split("\r\n").lastOption.getOrElse("")) }
        }
      }
      fork { sleep(15000000L * 250); simFailure(s"CoreMark timeout: $received") }
      sleep(2501)
      dut.io.reset #= false
      waitUntil(dut.io.result.toInt == 0x55 || dut.io.result.toInt >= 0xe0)
      assertEquals(dut.io.result.toInt, 0x55, received.toString)
      waitUntil(
        received.toString.contains("Quad CoreMark complete: CPU1-3 CRCs validated by CPU0\r\n")
      )
      val log = received.toString
      Files.write(out.resolve("uart.log"), log.getBytes(java.nio.charset.StandardCharsets.US_ASCII))
      for (
        id <- 0 until 3;
        (field, crc) <- Seq("crclist" -> "e714", "crcmatrix" -> "1fd7", "crcstate" -> "8e3a")
      )
        assert(
          log.linesIterator
            .exists(line => line.startsWith(s"[$id]$field") && line.trim.endsWith(s"0x$crc")),
          log
        )
      assert(log.contains("Iterations       : 3"), log)
      assert(log.contains("ERROR! Must execute for at least 10 secs for a valid result!"), log)
      assert(!log.contains("ERROR! Quad"), log)
    }
  }
}
