import argparse
import contextlib
import io
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import board_config
import fpga


class FlowTests(unittest.TestCase):
    def args(self, **changes):
        values = dict(board="example-board", action="build", dry_run=True,
                      output_dir=None, rom=None, bitstream=None, program_dir=None)
        values.update(changes)
        return argparse.Namespace(**values)

    def fixture(self, directory, vendor):
        root = Path(directory)
        board = root / "fpga/example-board"
        board.mkdir(parents=True)
        header = (board_config.ROOT / "fpga/tang-primer/board.h").read_text()
        (board / "board.h").write_text(header.replace("tang-primer", "example-board"))
        if vendor == "xilinx":
            settings = ("set board_part different-part\nset xdc_file {pins [1].xdc}\n"
                        "set source_files {{first file.v} second.v}\n")
        else:
            settings = "set project_file example.al\nset adc_file pins.adc\nset sdc_template clk.sdc.in\n"
        (board / "build.tcl").write_text(
            "set generator example.Generate\nset top example_top\n" + settings +
            f"source [file join $::env(J2_FPGA_TOOLS) {vendor}.tcl]\nfpga_run\n")
        return root, board

    def test_new_boards_use_either_vendor_without_registry(self):
        for vendor in ("xilinx", "anlogic"):
            with self.subTest(vendor=vendor), tempfile.TemporaryDirectory() as tmp:
                root, board = self.fixture(tmp, vendor)
                with patch.object(fpga, "ROOT", root), patch.object(board_config, "ROOT", root):
                    flow = fpga.Flow(self.args())
                    output = io.StringIO()
                    with contextlib.redirect_stdout(output):
                        flow.execute()
                    self.assertIn("example.Generate", output.getvalue())
                    self.assertIn(str(board / "build.tcl"), output.getvalue())
                    self.assertFalse((root / "build").exists(), "dry-run must not produce outputs")

    def test_checked_in_board_flows(self):
        for board, vendor, generator, top in (
            ("atk-s6-pro", "ise", "AtkS6Pro", "j2_atk_s6_pro"),
            ("tang-primer", "anlogic", "TangPrimer", "j2_tang_primer"),
            ("tang-primer-25k", "gowin", "TangPrimer25K", "j2_tang_primer_25k"),
            ("tang-primer-udi", "anlogic", "TangPrimerUdi", "j2_tang_primer_udi"),
            ("wukong-v1", "xilinx", "Wukong", "j2_wukong_v1"),
            ("wukong-v1-quad", "xilinx", "WukongQuad", "j2_wukong_v1_quad"),
        ):
            with self.subTest(board=board):
                flow = fpga.load_flow(board)
                self.assertEqual((flow["vendor"], flow["generator"], flow["top"]),
                                 (vendor, "j2.Generate_" + generator, top))
                self.assertFalse(set(flow) & board_config.load(board, {}).keys())

    def test_gowin_routed_timing(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            config = root / "config.tcl"
            config.write_text("set timing_clocks {sys_clk soc_clk}\n")
            check = root / "check.tcl"
            check.write_text("source [file join $::env(J2_FPGA_TOOLS) gowin.tcl]\n"
                             "gowin_check_timing timing.tr\n")
            env = dict(os.environ, J2_FPGA_ACTION="implement", J2_FPGA_CONFIG=str(config),
                       J2_FPGA_TOOLS=str(fpga.FPGA_TOOLS))
            report = ("<Numbers of Paths Analyzed>:122\n<Numbers of Setup Violated Endpoints>:0\n"
                      "<Numbers of Hold Violated Endpoints>:0\n"
                      "1 sys_clk 50.000(MHz) 156.000(MHz)\n2 soc_clk 25.000(MHz) 32.000(MHz)\n")
            for data, message in ((report, ""), (report.replace("Hold Violated Endpoints>:0",
                                                                "Hold Violated Endpoints>:1"), "Hold"),
                                  (report.replace("2 soc_clk", "2 other_clk"), "soc_clk")):
                with self.subTest(message=message):
                    (root / "timing.tr").write_text(data)
                    result = subprocess.run(["tclsh", check], cwd=root, env=env,
                                            capture_output=True, text=True)
                    self.assertEqual(result.returncode, int(bool(message)), result.stderr)
                    self.assertIn(message, result.stderr)

    def test_flash_boot_boards_require_the_loader(self):
        for header in board_config.ROOT.glob("fpga/*/board.h"):
            board = header.parent.name
            with self.subTest(board=board), self.assertRaisesRegex(ValueError, "requires its boot ROM"):
                fpga.Flow(self.args(board=board, rom="application.bin"))

    def test_atk_s6_pro_board_flow(self):
        flow = fpga.Flow(self.args(board="atk-s6-pro"))
        self.assertEqual(flow.p["work"].name, "ise")
        self.assertEqual(flow.profile["clockHz"], "32000000")
        self.assertEqual(int(flow.profile["memoryBase"]), 0x80000000)
        self.assertEqual(int(flow.profile["memoryBytes"]), 256 << 20)
        self.assertEqual(int(flow.profile["flashOffset"]), 1 << 20)
        self.assertEqual(int(flow.profile["configurationFlashBytes"]), 1 << 20)
        self.assertEqual(int(flow.profile["flashBytes"]), 16 << 20)
        with patch.object(flow, "run") as run:
            flow.execute()
        commands = [list(map(str, call.args[0])) for call in run.call_args_list]
        self.assertIn(["make", "-C", "sw/bootrom", "BOARD=atk-s6-pro"], commands)
        self.assertEqual(commands[-1], ["bash", str(fpga.ROOT / "tools/run_ise.sh"), str(flow.script)])

    def test_tang_udi_project_and_constraints(self):
        import re
        import xml.etree.ElementTree as ET
        boards = ("tang-primer", "tang-primer-udi")
        pins = {}
        for board in boards:
            flow = fpga.load_flow(board)
            paths = fpga.paths(board, flow)
            folder = paths["board_dir"]
            project = ET.parse(folder / flow["project_file"])
            self.assertEqual(project.findtext("TOP_MODULE/MODULE"), flow["top"])
            sources = project.find("Source_Files")
            self.assertIn(flow["top"] + ".v", [f.text for f in sources.findall("Verilog/File")])
            self.assertEqual(sources.findtext("ADC_FILE"), flow["adc_file"])
            self.assertEqual(sources.findtext("SDC_FILE"), Path(flow["sdc_template"]).stem)
            adc = (folder / flow["adc_file"]).read_text()
            pins[board] = dict(re.findall(r"set_pin_assignment \{([^}]+)\}\s+\{ LOCATION = (\w+);", adc))
            sdc = (folder / flow["sdc_template"]).read_text()
            inputs = set(re.findall(r"set_false_path -from \[get_ports (udi_\w+)\]", sdc))
            expected = {"udi_tck", "udi_tdi", "udi_tms", "udi_trst_n"} if board == "tang-primer-udi" else set()
            self.assertEqual(inputs, expected)
        normal, debug = (pins[board] for board in boards)
        self.assertEqual({k: v for k, v in normal.items() if k.startswith(("gpio", "rgb_led"))},
                         {"rgb_led[0]": "R3", "rgb_led[1]": "J14", "rgb_led[2]": "P13"})
        self.assertEqual((normal["i2c_scl"], normal["i2c_sda"]), ("A4", "A3"))
        self.assertFalse(any(name.startswith("udi_") for name in normal))
        self.assertEqual(debug, dict(normal, udi_tck="N5", udi_tdi="P5", udi_tdo="T7",
                                     udi_tms="R7", udi_trst_n="C15"))
        self.assertEqual(len(debug), len(set(debug.values())))

    def test_anlogic_timing_uses_profile_and_handles_bypass(self):
        template = (board_config.ROOT / "fpga/tang-primer/j2_tang_primer.sdc.in").read_text()
        profile = board_config.load("tang-primer", {})
        self.assertIn("31.250000", fpga.render_timing(template, dict(profile, usePll="1")))
        bypass = fpga.render_timing(template, dict(profile, clockHz="24000000", usePll="0"))
        self.assertNotIn("soc_clk", bypass)
        self.assertIn("41.666667", bypass)

    def test_missing_completion_marker_is_not_success(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, _ = self.fixture(tmp, "xilinx")
            with patch.object(fpga, "ROOT", root), patch.object(board_config, "ROOT", root):
                flow = fpga.Flow(self.args(dry_run=False, action="synth"))
                with patch.object(flow, "run"):
                    with self.assertRaisesRegex(RuntimeError, "synthesis.pass"):
                        flow.vendor_run("synth")

    def test_generation_failure_invalidates_old_bitstream_marker(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, _ = self.fixture(tmp, "xilinx")
            with patch.object(fpga, "ROOT", root), patch.object(board_config, "ROOT", root):
                flow = fpga.Flow(self.args(dry_run=False))
                flow.p["work"].mkdir(parents=True)
                marker = flow.p["work"] / "implementation.pass"
                marker.write_text("old success")
                with patch.object(flow, "generate_rtl", side_effect=RuntimeError("generation failed")):
                    with self.assertRaises(RuntimeError):
                        flow.execute()
                self.assertFalse(marker.exists())

    def test_xdc_clock_variables_are_visible_during_synthesis(self):
        tools_dir = board_config.ROOT / "tools/fpga"
        with tempfile.TemporaryDirectory() as tmp:
            root, board = self.fixture(tmp, "xilinx")
            with patch.object(fpga, "ROOT", root), patch.object(board_config, "ROOT", root):
                flow = fpga.Flow(self.args(dry_run=False, action="synth"))
                flow.configure()
            harness = root / "synth.tcl"
            harness.write_text('''
proc unknown {args} { return {} }
proc read_verilog {path} { lappend ::read_files [file tail $path] }
proc synth_design {args} {
    if {$::read_files ne {{first file.v} second.v}} { error "incorrect RTL sources: $::read_files" }
    if {[lindex $args end] ne "different-part"} { error "incorrect FPGA part: $args" }
    uplevel 1 {
        if {![info exists board_clock_period]} { error "XDC cannot see board clock" }
    }
}
source $::env(BOARD_ENTRY)
''')
            env = dict(os.environ, J2_FPGA_CONFIG=str(flow.config), J2_FPGA_ACTION="synth",
                       J2_FPGA_TOOLS=str(tools_dir), BOARD_ENTRY=str(board / "build.tcl"))
            subprocess.run(["tclsh", str(harness)], cwd=root, env=env, check=True)
            self.assertTrue((flow.p["work"] / "synthesis.pass").is_file())

    def test_generic_xilinx_programming_entry_and_marker(self):
        tools_dir = board_config.ROOT / "tools/fpga"
        with tempfile.TemporaryDirectory() as tmp:
            root, board = self.fixture(tmp, "xilinx")
            with patch.object(fpga, "ROOT", root), patch.object(board_config, "ROOT", root):
                flow = fpga.Flow(self.args(dry_run=False, action="program"))
                flow.configure()
            harness = root / "program.tcl"
            harness.write_text('''
proc open_hw_manager {} {}
proc connect_hw_server {} {}
proc get_hw_targets {} { return cable }
proc current_hw_target {args} {}
proc open_hw_target {} {}
proc get_hw_devices {args} { return device }
proc current_hw_device {args} {}
proc set_property {args} {}
proc program_hw_devices {args} {}
proc refresh_hw_device {args} {}
proc close_hw_manager {} {}
source $::env(BOARD_ENTRY)
''')
            env = dict(os.environ, J2_FPGA_CONFIG=str(flow.config), J2_FPGA_ACTION="program",
                       J2_FPGA_TOOLS=str(tools_dir), J2_FPGA_BITSTREAM="validated.bit",
                       BOARD_ENTRY=str(board / "build.tcl"))
            subprocess.run(["tclsh", str(harness)], cwd=root, env=env, check=True)
            self.assertEqual((root / "program.pass").read_text().strip(), "FPGA_PROGRAM_PASS")


if __name__ == "__main__":
    unittest.main()
