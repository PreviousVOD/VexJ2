#!/usr/bin/env python3
"""Run the same ISA application in the native SoC simulator and on FPGA boards."""
from board_config import add_uart_device_argument, build_root
import argparse
import contextlib
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import termios
import tty

from coremark import program_loader
import xip_image

ROOT = Path(__file__).resolve().parents[1]
MANUAL = ROOT / "docs/isa/REN_rej09b0171_superh_MAH_20040630.pdf"
PREDECODE = ROOT / "spinal/src/main/resources/j2_predecode.tsv"
MARKERS = (
    "Startup initialization passed",
    "APB4 subword tests passed", "XIP cache tests passed",
    "SDRAM tests passed", "CMT tests passed", "INTC tests passed",
    "ISA atomics passed (SRAM/SDRAM)", "ISA word fetch passed (SRAM/SDRAM)",
    "ISA forwarding passed",
    "ISA multiply pipeline passed", "ISA MAC saturation passed", "ISA exceptions passed",
    "ISA SH-2 illegal extensions passed", "ISA integer and flags passed",
    "ISA addressing and control passed", "ISA branch and trap passed",
    "ISA regression tests passed", "XIP CPU tests passed",
)


def validate(text):
    little = os.environ.get("J2_ENDIAN", "big") == "little"
    expected_bytes = "44332211" if little else "11223344"
    for marker in (*MARKERS, "SRAM bytes at increasing addresses: " + expected_bytes):
        if marker not in text:
            raise ValueError("missing completion marker: " + marker)
    if "FAIL" in text or "failed" in text or "Verify error" in text:
        raise ValueError("application or simulator reported a failure")


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def manual_forms():
    """Appendix A.1 covers the family. A.2 identifies the SH-DSP-only additions."""
    raw = subprocess.check_output(["pdftotext", "-layout", str(MANUAL), "-"], text=True)
    appendix = re.split(r"Table A\.1\s+CPU Instructions in Alphabetical Order", raw, maxsplit=1)[1]
    common, additions = appendix.split("Added CPU Instructions:", 1)
    dsp = re.split(r"Table A\.2\s+CPU Instructions in the SH-DSP Added since the SH-2", additions, maxsplit=1)[1]
    dsp = re.split(r"Table A\.3\s+CPU Instructions in the SH-2 Added since the SH-1", dsp, maxsplit=1)[0]
    word = r"\b([01nmid]{16})\b"
    # Both appendices describe the same DSP opcodes, occasionally using a different register letter.
    excluded = {re.sub("[nmid]", "?", pattern) for pattern in re.findall(word, dsp)}
    rows = re.findall(r"^([A-Z][\w./]*)[^\n]*?" + word, common, re.MULTILINE)
    manual = {pattern: mnemonic for mnemonic, pattern in rows if re.sub("[nmid]", "?", pattern) not in excluded}
    decoder = {}
    for row in PREDECODE.read_text().splitlines():
        pattern, _, name = row.split("\t")
        decoder[pattern] = name
    if len(manual) != 142 or manual.keys() != decoder.keys():
        raise ValueError(f"SH-2 manual/decoder mismatch: missing {manual.keys() - decoder.keys()}, "
                         f"extra {decoder.keys() - manual.keys()}")

    forms = {}
    for pattern, mnemonic in manual.items():
        # Keep the manual spelling (e.g. XTRCT) and the decoder's single-line operand list.
        _, *operands = decoder[pattern].replace(" /", "/").split(maxsplit=1)
        name = " ".join([mnemonic, *operands])
        mask = int("".join("1" if bit in "01" else "0" for bit in pattern), 2)
        forms[name] = (mask, int(re.sub("[nmid]", "0", pattern), 2))
    if len(forms) != len(manual):
        raise ValueError("duplicate SH-2 instruction form name")
    return forms


def coverage_report(path, forms):
    observed = {int(line, 16) for line in path.read_text().splitlines()}
    hits = {name: sum((opcode & mask) == value for opcode in observed)
            for name, (mask, value) in forms.items()}
    missing = [name for name, count in hits.items() if not count]
    if missing:
        raise ValueError(f"{path.name}: unexecuted SH-2 forms: " + ", ".join(missing))
    return hits


def application_entry(elf):
    nm = os.environ.get("CROSS", "sh-none-elf-") + "nm"
    nm = shutil.which(nm) or str(ROOT / "tools/local/sh-none-elf/bin" / nm)
    for line in subprocess.check_output([nm, "-n", str(elf)], text=True).splitlines():
        if line.endswith(" T _xip_start"):
            return int(line.split()[0], 16)
    raise ValueError(f"missing application entry in {elf}")


def reboot(device, log_path, timeout, board="tang-primer"):
    """Capture an independent boot from flash after volatile JTAG reconfiguration."""
    fd = os.open(device, os.O_RDWR | os.O_NOCTTY)
    try:
        tty.setraw(fd)
        attrs = termios.tcgetattr(fd)
        attrs[4] = attrs[5] = termios.B19200
        termios.tcsetattr(fd, termios.TCSANOW, attrs)
        termios.tcflush(fd, termios.TCIFLUSH)
        with log_path.with_suffix(".program.log").open("w") as program_log:
            proc = subprocess.Popen(["python3", str(ROOT / "tools/fpga.py"), "--board", board, "program"],
                                    cwd=ROOT, stdout=program_log, stderr=subprocess.STDOUT)
            try:
                with log_path.open("w") as log, contextlib.redirect_stdout(log):
                    xip_image.read_until(fd, [MARKERS[-1].encode()], timeout, bytearray())
                if proc.wait(timeout=15):
                    raise RuntimeError("FPGA programming failed")
            finally:
                if proc.poll() is None:
                    proc.terminate()
                    proc.wait(timeout=10)
    finally:
        os.close(fd)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("sim", "hardware"))
    parser.add_argument("--board", choices=("tang-primer", "tang-primer-25k", "atk-s6-pro"), default="tang-primer")
    parser.add_argument("--memory", choices=("xip", "sram", "sdram"), default=os.environ.get("ISA_MEMORY", "xip"),
                        help="execution memory of the built ISA payload")
    add_uart_device_argument(parser, required=False)
    parser.add_argument("--output", type=Path, default=build_root() / "isa-validation")
    parser.add_argument("--timeout", type=int, help="wall-clock seconds per run (default 900 in simulation, 180 on hardware)")
    args = parser.parse_args()
    if args.timeout is None:
        args.timeout = 900 if args.mode == "sim" else 180
    if args.mode == "sim" and args.board != "tang-primer":
        parser.error(f"use BOARD={args.board} board-sim for its pin-level simulator")
    if args.mode == "hardware" and not args.device:
        parser.error("hardware requires --device PORT or J2_UART_DEVICE")
    out = args.output.resolve() / args.mode
    if args.memory != "xip":
        out = out / args.memory
    out.mkdir(parents=True, exist_ok=True)
    result_path = out / "results.json"
    result_path.unlink(missing_ok=True)
    image = build_root() / args.board / ("app-" + args.memory) / "flash.bin"
    report = {"mode": args.mode, "board": args.board, "memory": args.memory, "image_sha256": digest(image), "runs": []}
    sources = list((ROOT / "spinal/src/main/scala").rglob("*.scala"))
    sources += list((ROOT / "sw/xipapp").glob("*"))
    sources += [Path(__file__), ROOT / "fpga" / args.board / "board.h"]
    if args.mode == "sim":
        sources.extend([ROOT / "verilog/verif/j2_xip_sim.cpp", ROOT / "verilog/verif/isa_coverage.sv",
                        MANUAL, PREDECODE])
    report["source_sha256"] = {str(p.relative_to(ROOT)): digest(p) for p in sources if p.is_file()}
    if args.mode == "sim":
        sim = build_root() / "verilog/xip_verif/Vj2_tang_primer"
        report["simulator_sha256"] = digest(sim)
        forms = manual_forms()
        entry = application_entry(image.with_name("main.elf"))
        report["instruction_forms"] = {}
        for name, flags in (("reset", []), ("cold", ["--cold-boot"]),
                            ("loader", ["--loader", "--cold-boot"])):
            log = out / (name + ".log")
            coverage = out / (name + ".opcodes")
            coverage.unlink(missing_ok=True)
            with log.open("w") as stream:
                subprocess.run([str(sim), str(image), *flags,
                                f"+isa_coverage={coverage}", f"+isa_entry={entry:x}"],
                               cwd=sim.parent, stdout=stream, stderr=subprocess.STDOUT,
                               timeout=args.timeout, check=True)
            validate(log.read_text())
            report["instruction_forms"][name] = coverage_report(coverage, forms)
            report["runs"].append(name)
            print(name + ": PASS", flush=True)
    else:
        from fpga import load_flow, paths
        flow = load_flow(args.board)
        layout = paths(args.board, flow)
        top = flow["top"]
        bitstream = layout["work"] / (top + flow.get("bitstream_suffix", ".bit"))
        report["bitstream_sha256"] = digest(bitstream)
        if flow["vendor"] in ("gowin", "ise"):
            if not (layout["work"] / "implementation.pass").is_file():
                raise ValueError("FPGA implementation has not passed")
            if flow["vendor"] == "ise":
                timing = layout["reports"] / (top + ".twr")
                if "All constraints were met." not in timing.read_text():
                    raise ValueError("FPGA timing has not passed")
            else:
                timing = layout["work"] / "impl/pnr" / (top + ".tr")
        else:
            timing = layout["reports"] / (top + "_timing.txt")
            errors = re.findall(r"(\d+) errors detected", timing.read_text())
            if not errors or any(int(count) for count in errors):
                raise ValueError("FPGA timing has not passed")
        report["timing_sha256"] = digest(timing)
        log = out / "upload.log"
        program_loader(args.device, log, 90, args.board)
        with log.open("w") as stream, contextlib.redirect_stdout(stream):
            xip_image.upload(image, args.device, False, MARKERS[-1].encode(), args.timeout)
        validate(log.read_text())
        report["runs"].append("upload")
        print("upload: PASS", flush=True)
        log = out / "reboot.log"
        reboot(args.device, log, args.timeout, args.board)
        validate(log.read_text())
        report["runs"].append("reboot")
        print("reboot: PASS", flush=True)
    report["complete"] = True
    result_path.write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main()
