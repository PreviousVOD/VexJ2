#!/usr/bin/env python3
"""Run CoreMark on Wukong CPU1-3 with CPU0 collecting the aggregate result."""
import argparse
import json
import os
from pathlib import Path
import subprocess

from board_config import ROOT, add_uart_device_argument, load
from coremark import check_sources, parse_result, sha, validate_cmt_interrupts


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    add_uart_device_argument(parser)
    parser.add_argument("--iterations", type=int, default=300)
    parser.add_argument("--memory", choices=("xip", "ddr"), default="xip")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--timeout", type=int, default=360)
    args = parser.parse_args()
    if args.iterations < 1:
        parser.error("iterations must be positive")
    board = "wukong-v1-quad"
    profile = load(board)
    clock_hz = int(profile["clockHz"])
    upstream = check_sources()
    out = (args.output or ROOT / "build/coremark/wukong-v1-quad" / (args.memory + "-hardware")).resolve()
    out.mkdir(parents=True, exist_ok=True)
    (out / "results.json").unlink(missing_ok=True)
    env = dict(os.environ)
    env["PATH"] = str(ROOT / "tools/local/sh-none-elf/bin") + os.pathsep + env["PATH"]
    results = []
    for run in ("performance", "validation"):
        subprocess.run(["make", "-C", str(ROOT / "sw/coremark"), f"BOARD={board}", "QUAD=1",
                        f"ITERATIONS={args.iterations}", f"RUN={run}", f"MEMORY={args.memory}"], env=env, check=True)
        firmware = ROOT / f"build/sw/coremark/{board}/{clock_hz}/{run}-{args.iterations}-quad-uart19200"
        if args.memory == "ddr":
            firmware = firmware.with_name(firmware.name + "-ddr")
        run_out = out / run
        subprocess.run(["python3", str(ROOT / "tools/check_wukong_boot.py"), "--board", board, "--device", args.device,
                        "--upload", "--image", str(firmware / "flash.bin"), "--output", str(run_out),
                        "--timeout", str(args.timeout), "--expect",
                        "Quad CoreMark complete: CPU1-3 CRCs validated by CPU0"], check=True)
        text = (run_out / "uart.log").read_text()
        result = parse_result(text, run, args.iterations, clock_hz, contexts=3)
        result["cmt_interrupts"] = validate_cmt_interrupts(text, result)
        result["firmware_sha256"] = sha(firmware / "flash.bin")
        result["hardware"] = json.loads((run_out / "results.json").read_text())
        for worker in result["workers"]:
            worker["cpu"] = worker["context"] + 1
        results.append(result)
        print(f"{run}: {result['iterations_per_second']:.6f} aggregate iterations/s, "
              f"{result['seconds']:.6f} s, all three worker CRCs valid", flush=True)
    report = dict(complete=True, board=board, clock_hz=clock_hz, collector_cpu=0, worker_cpus=[1, 2, 3],
                  memory=("shared DDR3 code/rodata/data/stacks; 2000 bytes per worker" if args.memory == "ddr" else
                          "shared SPI XIP code/rodata and SRAM data/stacks; 2000 bytes per worker"),
                  upstream_revision=upstream["revision"],
                  source_revision=subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
                  source_sha256={str(path.relative_to(ROOT)): sha(path)
                                 for path in sorted((ROOT / "sw/coremark").glob("*")) if path.is_file()},
                  results=results)
    (out / "results.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main()
