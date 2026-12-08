import tempfile
import unittest
from pathlib import Path
from board_config import ROOT, generate, load, load_file, validate, tcl_quote


class BoardConfigTests(unittest.TestCase):
    def test_quad_firmware_controls(self):
        profile = load("wukong-v1-quad", {})
        self.assertEqual(profile["coreCount"], "4")
        self.assertEqual(int(profile["ipcBase"], 0), 0x40008000)
        self.assertEqual(int(profile["coreControlBase"], 0), 0x40009000)

    def test_25k_xip_layout(self):
        profile = load("tang-primer-25k", {})
        self.assertEqual((profile["clockHz"], profile["sramBytes"]), ("32000000", "32768"))
        self.assertEqual(load("tang-primer-25k", {"J2_CLOCK_HZ": "25000000"})["clockHz"], "25000000")
        self.assertEqual(int(profile["memoryBytes"]), 64 << 20)
        self.assertEqual(int(profile["configurationFlashBytes"]), 1 << 20)
        self.assertEqual(int(profile["flashOffset"]), 1 << 20)
        self.assertEqual(int(profile["xipBytes"]), 1 << 20)
        self.assertEqual(int(profile["flashBytes"]), 8 << 20)

    def test_internal_memory_only_profile(self):
        profile = load("atk-s6-pro", {})
        profile["bramBootOnly"] = "1"
        profile.pop("memoryBase")
        profile.pop("memoryBytes")
        validate(profile)
        for incomplete in (dict(profile, memoryBase="0"), dict(profile, memoryBytes="0")):
            with self.assertRaises(ValueError):
                validate(incomplete)

    def test_override_isolation_and_bypass(self):
        env = dict(J2_CLOCK_HZ="24000000", J2_USE_PLL="0")
        self.assertEqual(load("tang-primer", env)["clockHz"], "24000000")
        self.assertEqual(load("wukong-v1", env)["clockHz"], "72000000")

    def test_invalid_hardware_and_flash_windows(self):
        for board in ("tang-primer", "wukong-v1"):
            for key, value in (("xipBytes", "0x2000000"), ("memoryBase", "0x80000001")):
                with self.subTest(board=board, key=key), self.assertRaises(ValueError):
                    validate(dict(load(board, {}), **{key: value}))

    def test_new_board_without_registry(self):
        with tempfile.TemporaryDirectory() as tmp:
            header = Path(tmp) / "board.h"
            source = ROOT / "fpga/wukong-v1/board.h"
            header.write_text(source.read_text().replace('"wukong-v1"', '"example-board"')
                              .replace("0x00008000", "(32U * 1024U)"))
            values = load_file(header, {})
            self.assertEqual(values["name"], "example-board")
            self.assertEqual(int(values["sramBytes"]), 32768)

    def test_tcl_values_are_data(self):
        import subprocess
        value = 'part [error bad] $name "quoted" \\ path'
        script = f"set part {tcl_quote(value)}\nputs $part\n"
        result = subprocess.run(["tclsh"], input=script, text=True, capture_output=True, check=True)
        self.assertEqual(result.stdout.strip(), value)

    def test_generated_clock_constraints(self):
        for board in ("tang-primer", "wukong-v1"):
            with tempfile.TemporaryDirectory() as tmp:
                out = Path(tmp)
                profile = load(board, {})
                generate(profile, out)
                timing = out / "board.tcl"
                period = 1e9 / int(profile["inputClockHz"])
                self.assertIn(f"set board_clock_period {period:.6f}", (out / "board.tcl").read_text())
                stamp = timing.stat().st_mtime_ns
                generate(profile, out)
                self.assertEqual(timing.stat().st_mtime_ns, stamp)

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
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            header = out / "board.h"
            source = (ROOT / "fpga/wukong-v1/board.h").read_text()
            for old, new in (("0x40001000", "0x40006000"), ("0x40003000", "0x40007000"),
                             ("0x40002000", "0x40008000"), ("0x40004000", "0x40009000")):
                source = source.replace(old, new)
            header.write_text(source)
            includes = ['-I', str(out), '-include', str(header), '-I', str(root / 'sw/include')]
            source = '#include "j2_scif_regs.h"\n#include "j2_cmt_regs.h"\n#include "board.h"\n'
            subprocess.run(['cc', *includes, '-x', 'c', '-c', '-o', str(out / 'c.o'), '-'],
                           input=source + '#include "j2_intc_regs.h"\n'
                           '_Static_assert(J2_INTC_BASE + J2_INTC_ISER_OFFSET == 0xe0000910, "INTC enable address");\n'
                           'void enable_irq(unsigned irq) { J2_INTC_ISER(irq / 32U) = J2_INTC_IRQ_MASK(irq); }\n'
                           '_Static_assert(J2_SCIF_BASE == 0x40006000, "SCIF base");\n'
                           '_Static_assert(J2_CMT_CMCSR_ADDRESS(1) == 0x40007008, "CMT base");\n'
                           '_Static_assert(J2_SPI_CONTROL_BASE == 0x40008000, "SPI control");\n'
                           '_Static_assert(J2_XIP_CACHE_CONTROL_BASE == 0x40009000, "cache control");\n',
                           text=True, check=True)
            subprocess.run(['cc', *includes, '-x', 'assembler-with-cpp', '-c',
                            '-o', str(out / 'asm.o'), '-'],
                           input=source + '.long J2_SCIF_BASE + J2_SCIF_SCFTDR\n.long J2_CMT_CMCSR_ADDRESS(0)\n.long J2_VECTOR_SCIF_RXI\n.long J2_SPI_CONTROL_BASE\n.long J2_XIP_CACHE_CONTROL_BASE\n',
                           text=True, check=True)


if __name__ == "__main__":
    unittest.main()
