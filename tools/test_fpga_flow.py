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
                      rom=None, bitstream=None, program_dir=None)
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
            ("tang-primer", "anlogic", "TangPrimer", "j2_tang_primer"),
            ("wukong-v1", "xilinx", "Wukong", "j2_wukong_v1"),
            ("wukong-v1-quad", "xilinx", "WukongQuad", "j2_wukong_v1_quad"),
        ):
            with self.subTest(board=board):
                flow = fpga.load_flow(board)
                self.assertEqual((flow["vendor"], flow["generator"], flow["top"]),
                                 (vendor, "j2.Generate_" + generator, top))
                self.assertFalse(set(flow) & board_config.load(board, {}).keys())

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
