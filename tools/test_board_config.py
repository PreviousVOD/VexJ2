import tempfile
import unittest
from pathlib import Path
from board_config import generate, load, load_file, validate, tcl_quote


class BoardConfigTests(unittest.TestCase):
    def test_quad_profile_and_firmware_controls(self):
        profile = load("wukong-v1-quad", {})
        self.assertEqual(profile["coreCount"], "4")
        self.assertEqual(profile["generator"], "j2.Generate_WukongQuad")
        self.assertEqual(profile["clockHz"], "64000000")
        self.assertEqual(profile["interruptSources"].split(",")[-1], "IPC")
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            generate(profile, out)
            header = (out / "rom/board.h").read_text()
            for macro, key in (("J2_CORE_COUNT", "coreCount"),
                               ("J2_IPC_BASE", "ipcBase"),
                               ("J2_CORE_CONTROL_BASE", "coreControlBase")):
                self.assertIn(f"#define {macro} {int(profile[key], 0)}u", header)

    def test_shared_schema(self):
        tang = load("tang-primer", {})
        wukong = load("wukong-v1", {})
        self.assertEqual(tang["memoryType"], "sdram")
        self.assertEqual(wukong["memoryType"], "ddr3")
        for profile in (tang, wukong):
            self.assertEqual(profile["scifFifoDepth"], "4")

    def test_xip_cache_geometry(self):
        profile = load("wukong-v1", {})
        keys = ("xipCacheBytes", "xipCacheLineBytes", "xipCacheWays")
        self.assertEqual([profile[k] for k in keys], ["8192", "32", "4"])
        legacy = validate({k: v for k, v in profile.items() if k not in keys})
        self.assertEqual([legacy[k] for k in keys], ["4096", "32", "2"])
        for ways in (1, 2, 4, 8):
            validate(dict(profile, xipCacheWays=str(ways), xipCacheLineBytes="64"))
        for changes in ({"xipCacheWays": "0"}, {"xipCacheWays": "3"}, {"xipCacheWays": "256"},
                        {"xipCacheLineBytes": "4"}, {"xipCacheBytes": "0x100000000"},
                        {"xipBase": "0x10000020", "xipCacheLineBytes": "64"}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                validate(dict(profile, **changes))

    def test_override_isolation_and_bypass(self):
        env = dict(J2_CLOCK_HZ="24000000", J2_USE_PLL="0")
        self.assertEqual(load("tang-primer", env)["clockHz"], "24000000")
        self.assertEqual(load("wukong-v1", env)["clockHz"], "72000000")
        self.assertEqual(load("tang-primer", dict(J2_USE_PLL="0"))["usePll"], "0")

    def test_invalid_hardware_and_flash_windows(self):
        for board in ("tang-primer", "wukong-v1"):
            for key, value in (("xipBytes", "0x2000000"), ("memoryBase", "0x80000001")):
                with self.subTest(board=board, key=key), self.assertRaises(ValueError):
                    validate(dict(load(board, {}), **{key: value}))

    def test_new_board_without_registry(self):
        profile = dict(load("wukong-v1", {}), name="example-board", part="another-fpga",
                       memoryType="psram", memoryBytes="0x02000000", clockHz="40000000",
                       uartBaud="115200", clockHzEnv="EXAMPLE_CLOCK")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "board.properties"
            path.write_text("\n".join(f"{k}={v}" for k, v in profile.items()))
            result = load_file(path, dict(EXAMPLE_CLOCK="48000000"))
            self.assertEqual(result["name"], "example-board")
            self.assertEqual(result["clockHz"], "48000000")

    def test_tcl_values_are_data(self):
        import subprocess
        value = 'part [error bad] $name "quoted" \\ path'
        script = f"set part {tcl_quote(value)}\nputs $part\n"
        result = subprocess.run(["tclsh"], input=script, text=True, capture_output=True, check=True)
        self.assertEqual(result.stdout.strip(), value)

    def test_generated_header_and_clock_constraints(self):
        for board in ("tang-primer", "wukong-v1"):
            with tempfile.TemporaryDirectory() as tmp:
                out = Path(tmp)
                profile = load(board, {})
                generate(profile, out)
                header = out / "rom/board.h"
                self.assertIn(f'#define J2_CLOCK_HZ {profile["clockHz"]}u', header.read_text())
                self.assertIn(profile["part"], (out / "board.tcl").read_text())
                stamp = header.stat().st_mtime_ns
                generate(profile, out)
                self.assertEqual(header.stat().st_mtime_ns, stamp)

    def test_sram_size_and_address_overlap(self):
        profile = load("wukong-v1", {})
        self.assertEqual(validate(dict(profile, sramBytes="65536"))["sramBytes"], "65536")
        for size in ("0", "2048", "49152", "0x10000000", "0x100000000"):
            with self.subTest(size=size), self.assertRaises(ValueError):
                validate(dict(profile, sramBytes=size))

    def test_boot_peripheral_address_validation(self):
        profile = load("wukong-v1", {})
        moved = validate(dict(profile, scifBase="0x40006000", cmtBase="0x40007000"))
        self.assertEqual(moved["scifBase"], "0x40006000")
        for key, value in (("scifBase", "-4096"), ("scifBase", "0x40006001"),
                           ("cmtBase", "0x100000000"), ("cmtBase", profile["scifBase"]),
                           ("scifBase", "0xe0000000"), ("spiControlBase", "0x40008001"),
                           ("spiControlBase", profile["scifBase"]),
                           ("xipCacheControlBase", profile["spiControlBase"]),
                           ("xipCacheControlBase", "0xe0000000")):
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                validate(dict(profile, **{key: value}))

    def test_external_ip_region_and_quad_controls(self):
        profile = load("wukong-v1-quad", {})
        self.assertEqual(validate(dict(profile, scifBase="0x4ffff000"))["scifBase"], "0x4ffff000")
        for key, value in (("scifBase", "0xff001000"), ("cmtBase", "0x50000000"),
                           ("scifBase", "0x40000000"), ("ipcBase", "0xe0000000"),
                           ("coreControlBase", profile["ipcBase"]),
                           ("ipcBase", "0x40008001")):
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                validate(dict(profile, **{key: value}))

    def test_interrupt_sources_validate_and_generate_per_board(self):
        profile = load("tang-primer", {})
        for sources in ("", ",".join(f"IRQ_{i}" for i in range(192))):
            validate(dict(profile, interruptSources=sources))
        for sources in ("CMT0,CMT0", "CMT0,", "bad-name",
                        ",".join(f"IRQ_{i}" for i in range(193))):
            with self.subTest(sources=sources), self.assertRaises(ValueError):
                validate(dict(profile, interruptSources=sources))
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            generate(dict(profile, interruptSources="SCIF_RXI,CMT0,EXTRA"), out)
            header = "\n".join(" ".join(line.split()) for line in (out / "include/j2_board_irqs.h").read_text().splitlines())
            self.assertIn("#define J2_INTC_SOURCE_COUNT 3\n", header)
            self.assertIn("#define J2_IRQ_SCIF_RXI 0\n", header)
            self.assertIn("#define J2_VECTOR_CMT0 65\n", header)
            self.assertNotIn("J2_IRQ_SCIF_ERI", header)

    def test_scif_fifo_depth(self):
        profile = load("wukong-v1", {})
        for depth in (0, 1, 3, 4, 16, 255):
            validate(dict(profile, scifFifoDepth=str(depth)))
        for depth in (-1, 256, 1 << 32):
            with self.subTest(depth=depth), self.assertRaises(ValueError):
                validate(dict(profile, scifFifoDepth=str(depth)))

    def test_relocated_header_works_in_c_and_assembly(self):
        import subprocess
        root = Path(__file__).resolve().parents[1]
        profile = validate(dict(load("wukong-v1", {}),
                                scifBase="0x40006000", cmtBase="0x40007000",
                                spiControlBase="0x40008000", xipCacheControlBase="0x40009000"))
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            generate(profile, out)
            includes = ['-I', str(out / 'include'), '-include', str(out / 'rom/board.h'), '-I', str(root / 'sw/include')]
            source = '#include "scif.h"\n#include "cmt.h"\n#include "j2_board_irqs.h"\n'
            subprocess.run(['cc', *includes, '-x', 'c', '-c', '-o', str(out / 'c.o'), '-'],
                           input=source + '_Static_assert(SCIF_BASE == 0x40006000, "SCIF base");\n'
                           '_Static_assert(CMT_CMCSR_ADDRESS(1) == 0x40007008, "CMT base");\n'
                           '_Static_assert(J2_SPI_CONTROL_BASE == 0x40008000, "SPI control");\n'
                           '_Static_assert(J2_XIP_CACHE_CONTROL_BASE == 0x40009000, "cache control");\n',
                           text=True, check=True)
            subprocess.run(['cc', *includes, '-x', 'assembler-with-cpp', '-c',
                            '-o', str(out / 'asm.o'), '-'],
                           input=source + '.long SCIF_BASE + SCIF_SCFTDR\n.long CMT_CMCSR_ADDRESS(0)\n.long J2_VECTOR_SCIF_RXI\n.long J2_SPI_CONTROL_BASE\n.long J2_XIP_CACHE_CONTROL_BASE\n',
                           text=True, check=True)


if __name__ == "__main__":
    unittest.main()
