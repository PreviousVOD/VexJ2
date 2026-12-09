#!/usr/bin/env python3
"""Validate asynchronous UDI breaks and hardware PC breakpoints during Tang CoreMark."""
import argparse
from contextlib import contextmanager, nullcontext
import os
from pathlib import Path
import random
import re
import shlex
import subprocess

import serial

from board_config import add_uart_device_argument, load as load_board
from coremark import COMPLETE, ROOT, parse_result, validate_cmt_interrupts


def elf_symbols(prefix, elf):
    nm = subprocess.check_output([str(prefix) + "nm", "-n", elf], cwd=ROOT, text=True)
    return {name: int(addr, 16) for addr, name in
            re.findall(r"^([0-9a-fA-F]+) \w (\S+)$", nm, re.M)}


@contextmanager
def xip_slot(cmd, prefix, firmware, out):
    # SPI array writes use the existing ROM driver, executing outside the XIP window.
    rom = elf_symbols(prefix, "build/tang-primer-udi/rom/main.elf")
    image = firmware / "main.bin"
    content = (ROOT / image).read_bytes()
    if not 0 < len(content) <= 0x4000:
        raise ValueError("CoreMark exceeds the 16 KiB SRAM staging buffer")
    blank = out / "erased.bin"
    staged = out / "staged.bin"
    blank.write_bytes(bytes([255]) * 65536)
    staged.write_bytes(content.ljust(65536, b"\xff"))

    def run(staging):
        args = list(cmd)
        for setting in ("gdb port disabled", "tcl port disabled", "telnet port disabled",
                        f"set staging {int(staging)}", f"set size {len(content)}",
                        f"set image {image}", f"set blank {{{blank}}}", f"set staged {{{staged}}}"):
            args += ["-c", setting]
        for var, symbol in (("flash_init", "_flash_init_and_test"),
                            ("flash_program", "_flash_program"), ("flash_erase", "_flash_erase")):
            args += ["-c", f"set {var} {rom[symbol]:#x}"]
        with (out / ("program.log" if staging else "restore.log")).open("w") as log:
            subprocess.run(args + ["-f", "sw/ase/coremark-xip-slot.cfg"], cwd=ROOT, check=True,
                           timeout=90, stdout=log, stderr=subprocess.STDOUT)

    run(True)
    try:
        yield
    finally:
        run(False)


def run_openocd(cmd, firmware, out, prefix, seed):
    symbols = elf_symbols(prefix, firmware / "main.elf")
    rng = random.Random(seed)
    sites = ["_core_bench_list", "_core_bench_matrix", "_core_bench_state", "_crcu16"]
    rng.shuffle(sites)
    schedule = " ".join(f"{{{rng.randint(300, 3300)} {symbols[site]:#x}}}" for site in sites)
    print(f"seed={seed:#x} schedule={schedule} logs={out}", flush=True)

    for setting in ("tcl_port disabled", "telnet_port disabled", "gdb_port disabled",
                    f"set image {firmware}/main.bin", f"set schedule {{{schedule}}}"):
        cmd += ["-c", setting]
    for var, sym in (("entry", "_coremark_start"), ("iterate", "_iterate"),
                     ("finish", "_stop_time"), ("text_end", "_data_start"),
                     ("isr_increment", "coremark_cmt_increment"), ("counter", "_cmt_overflows"),
                     ("done", "_coremark_done")):
        cmd += ["-c", f"set {var} {symbols[sym]:#x}"]
    cmd += ["-f", "sw/ase/test-coremark-breakpoints.cfg"]

    with (out / "openocd.log").open("w") as log:
        subprocess.run(cmd, cwd=ROOT, check=True, timeout=180,
                       stdout=log, stderr=subprocess.STDOUT)
    # ISR comparator, forced BREAK in the ISR, RTE destination, stop_time, completion.
    return ["0c", "04"] + ["0c", "04"] * len(sites) + ["04", "0c", "04", "04", "04"]


def run_gdb(cmd, firmware, out, gdb, memory, stack_limit):
    # OpenOCD and GDB communicate over a private pipe. A fixed TCP port could
    # accidentally connect the test to an already-running debugger.
    for setting in ("gdb port pipe", "tcl_port disabled", "telnet_port disabled",
                    f"log_output {{{out / 'openocd.log'}}}"):
        cmd += ["-c", setting]
    commands = [gdb, "-nx", "-batch", firmware / "main.elf",
                "-ex", "set remotetimeout 120",
                "-ex", "target extended-remote | " + shlex.join([str(arg) for arg in cmd]),
                "-ex", f"set $stack_limit = {stack_limit:#x}",
                "-ex", "load" if memory != "xip" else "set $pc = &coremark_start",
                "-x", "sw/ase/test-coremark.gdb",
                "-ex", "detach"]
    with (out / "gdb.log").open("w") as log:
        subprocess.run(commands, cwd=ROOT, check=True, timeout=240,
                       stdout=log, stderr=subprocess.STDOUT)
    output = (out / "gdb.log").read_text()
    for section in (".text", ".eh_frame", ".data"):
        pattern = rf"^Section {re.escape(section)}, range 0x[0-9a-f]+ -- 0x[0-9a-f]+: matched\.$"
        if not re.search(pattern, output, re.M):
            raise ValueError(f"GDB did not verify {section}; see {out / 'gdb.log'}")
    return ["0c", "04", "04", "04"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seed", type=lambda value: int(value, 0), default=0x4a32)
    parser.add_argument("--gdb", metavar="SH_GDB",
                        help="run the register and hardware-breakpoint case with this SH GDB")
    parser.add_argument("--memory", choices=("sram", "xip", "sdram"), default="sram")
    add_uart_device_argument(parser)
    parser.add_argument("--openocd", default=os.environ.get("SH_OPENOCD", "openocd"),
                        help="SuperH OpenOCD executable (default: SH_OPENOCD or openocd on PATH)")
    args = parser.parse_args()
    profile = load_board("tang-primer-udi")
    hz = int(profile["clockHz"])
    iterations = 300
    memory = args.memory
    if memory != "sram" and not args.gdb:
        parser.error("--gdb is required for XIP and SDRAM")
    prefix = ROOT / "tools/local/sh-none-elf/bin/sh-none-elf-"
    subprocess.run(["make", "-C", "sw/ase"], cwd=ROOT, check=True)
    xip_base = "0x100f0000"
    extra = [f"DEBUG_XIP_BASE={xip_base}"] if memory == "xip" else []
    subprocess.run(["make", "-C", "sw/coremark", "BOARD=tang-primer-udi", f"MEMORY={memory}",
                    "RUN=performance", f"ITERATIONS={iterations}", f"J2_CLOCK_HZ={hz}",
                    f"CROSS={prefix}", *extra], cwd=ROOT, check=True)
    base_dir = Path(f"build/sw/coremark/tang-primer-udi/{hz}")
    suffix = f"-{memory}" if memory != "xip" else f"-debug-{xip_base}"
    firmware = base_dir / f"performance-{iterations}{suffix}"
    name = f"coremark-gdb-{memory}" if args.gdb else f"coremark-{args.seed}"
    out = ROOT / "build/tang-primer-udi/probe" / name
    out.mkdir(parents=True, exist_ok=True)
    executable = str(Path(args.openocd).resolve()) if "/" in args.openocd else args.openocd
    cmd = [executable, "-d3", "-f", "fpga/tang-primer-udi/udi-openocd.cfg"]
    slot = xip_slot(list(cmd), prefix, firmware, out) if memory == "xip" else nullcontext()
    with serial.Serial(args.device, int(profile["uartBaud"]),
                       timeout=5, exclusive=True) as uart, slot:
        uart.reset_input_buffer()
        if args.gdb:
            stack_limit = (int(profile["memoryBase"], 0) + int(profile["memoryBytes"], 0)
                           if memory == "sdram" else 0x8000 + int(profile["sramBytes"], 0))
            expected = run_gdb(cmd, firmware, out, args.gdb, memory, stack_limit)
        else:
            expected = run_openocd(cmd, firmware, out, prefix, args.seed)
        start = b"J2 CoreMark start\r\n"
        end = COMPLETE + b"\r\n"
        output = uart.read_until(end)
        (out / "uart.log").write_bytes(output)
        if start not in output or not output.endswith(end):
            raise ValueError(f"Incomplete CoreMark console output; see {out / 'uart.log'}")
        report = output[output.index(start):].decode("ascii")
    trace = (out / "openocd.log").read_text()
    reasons = re.findall(r"monitor break reached, marker=0x42524b(..)", trace)
    if reasons != expected or "not our breakpoint?" in trace:
        raise ValueError(f"Unexpected hardware stop evidence in OpenOCD trace: {reasons}")
    result = parse_result(report, "performance", iterations, hz, require_duration=False)
    interrupts = validate_cmt_interrupts(report, result)
    if result["crcfinal"] != 0x5275:
        raise ValueError(f"Incorrect 300-iteration final CRC: {result['crcfinal']:#06x}")
    print(f"PASS: {memory} hardware breakpoint test, "
          f"final CRC=0x{result['crcfinal']:04x}, CMT interrupts={interrupts}")


if __name__ == "__main__":
    main()
