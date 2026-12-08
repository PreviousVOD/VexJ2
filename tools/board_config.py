#!/usr/bin/env python3
"""Read firmware constants from a board C header and render FPGA clock constraints."""
import argparse
import os
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def add_uart_device_argument(parser, *, required=True):
    device = os.environ.get("J2_UART_DEVICE") or None
    parser.add_argument("--device", metavar="PORT", default=device,
                        required=required and device is None,
                        help="host UART port (defaults to the J2_UART_DEVICE environment variable)")


def build_root():
    order = os.environ.get("J2_ENDIAN", "big")
    if order not in ("big", "little"):
        raise ValueError("J2_ENDIAN must be big or little")
    return ROOT / "build" / ("little" if order == "little" else "")


# Keep the existing command-line keys used by Make and the board tools.
MACROS = {
    "bramBootOnly": "J2_BRAM_BOOT_ONLY",
    "name": "J2_BOARD_NAME", "clockHz": "J2_CLOCK_HZ", "inputClockHz": "J2_INPUT_CLOCK_HZ",
    "uartBaud": "J2_UART_BAUD", "scifFifoDepth": "J2_SCIF_FIFO_DEPTH",
    "scifBase": "J2_SCIF_BASE", "cmtBase": "J2_CMT_BASE", "spiControlBase": "J2_SPI_CONTROL_BASE",
    "xipCacheControlBase": "J2_XIP_CACHE_CONTROL_BASE", "sramBytes": "J2_SRAM_BYTES",
    "xipBase": "J2_XIP_BASE", "xipBytes": "J2_XIP_BYTES", "flashBytes": "J2_FLASH_BYTES",
    "flashOffset": "J2_FLASH_OFFSET", "memoryBase": "J2_MEMORY_BASE", "memoryBytes": "J2_MEMORY_BYTES",
    "configurationFlashBytes": "J2_CONFIGURATION_FLASH_BYTES",
    "configurationSlotBytes": "J2_CONFIGURATION_SLOT_BYTES", "coreCount": "J2_CORE_COUNT",
    "i2cBase": "J2_I2C_BASE", "ipcBase": "J2_IPC_BASE", "coreControlBase": "J2_CORE_CONTROL_BASE",
}


def validate(values):
    number = lambda key: int(values[key], 0)
    clock = number("clockHz")
    if not 0 < clock < (1 << 31) or number("inputClockHz") <= 0:
        raise ValueError("invalid board clock")
    sram = number("sramBytes")
    if sram < 4096 or sram & (sram - 1) or 0x8000 + sram > 0x40000000:
        raise ValueError("invalid SRAM size or address window")
    if not 0 <= number("scifFifoDepth") <= 255:
        raise ValueError("SCIF FIFO depth must be 0–255")
    if number("uartBaud") <= 0 or clock // number("uartBaud") < 5:
        raise ValueError("unsupported UART configuration")
    windows = []
    if values.get("bramBootOnly") != "1" or {"memoryBase", "memoryBytes"} & values.keys():
        if "memoryBase" not in values or "memoryBytes" not in values:
            raise ValueError("external memory requires both base and size")
        windows.append(("memoryBase", "memoryBytes"))
        if number("memoryBase") % 16:
            raise ValueError("memory base must be 16-byte aligned")
    control_keys = ["scifBase", "cmtBase"]
    if values.get("bramBootOnly") != "1":
        windows.append(("xipBase", "xipBytes"))
        control_keys.extend(("spiControlBase", "xipCacheControlBase"))
        if not (0 <= 2 * number("configurationSlotBytes") <= number("configurationFlashBytes")):
            raise ValueError("invalid configuration flash layout")
        if not (0 <= number("flashOffset") < number("flashOffset") + number("xipBytes")
                <= min(number("flashBytes"), 1 << 24)):
            raise ValueError("application XIP partition exceeds flash or 24-bit controller range")
        if number("flashOffset") % 65536 or number("xipBytes") % 65536:
            raise ValueError("application partition must align to erase sectors")
    for base, size in windows:
        if not (0 <= number(base) < number(base) + number(size) <= 1 << 32):
            raise ValueError("invalid address window")
    control_keys += tuple(key for key in ("ipcBase", "coreControlBase", "i2cBase") if key in values)
    for key in control_keys:
        base = number(key)
        if base % 4096 or not 0x40000000 <= base < base + 4096 <= 0x50000000:
            raise ValueError("peripheral control windows must be 4 KiB aligned within external IP space")
    if len({number(key) for key in control_keys}) != len(control_keys):
        raise ValueError("peripheral control windows overlap")
    if any(number(key) == 0x40000000 for key in control_keys):
        raise ValueError("peripheral control overlaps GPIO")
    for base, size in windows:
        if 0x8000 < number(base) + number(size) and number(base) < 0x8000 + sram:
            raise ValueError("SRAM overlaps another memory window")
    return values


def load(board, environment=None):
    return load_file(ROOT / "fpga" / board / "board.h", environment)


def load_file(path, environment=None):
    environment = os.environ if environment is None else environment
    # Compile with the host compiler so aliases, integer suffixes and C expressions
    # have the same meaning as in firmware. Only the selected board contributes macros.
    source = ["#include <stdio.h>", "int main(void) {"]
    for key, macro in MACROS.items():
        if key == "name":
            statement = f'printf("{key} %s\\n", {macro});'
        else:
            statement = f'printf("{key} %lld\\n", (long long)({macro}));'
        source.extend([f"#ifdef {macro}", statement, "#endif"])
    source.append("return 0; }")
    with tempfile.TemporaryDirectory() as tmp:
        executable = Path(tmp) / "read-board"
        command = ["cc", "-std=c11", "-include", str(path)]
        if "J2_CLOCK_HZ" in environment:
            try:
                clock = str(int(environment["J2_CLOCK_HZ"], 0))
            except ValueError:
                # Only boards opting into this override should reject an invalid value.
                clock = "INVALID_J2_CLOCK_HZ"
            command.append("-DJ2_BOARD_CLOCK_OVERRIDE=" + clock)
        subprocess.run(command + ["-x", "c", "-", "-o", str(executable)],
                       input="\n".join(source), text=True, check=True)
        output = subprocess.check_output([executable], text=True)
    return validate(dict(line.split(maxsplit=1) for line in output.splitlines()))


def tcl_quote(value):
    value = str(value)
    for old, new in (("\\", "\\\\"), ("$", "\\$"), ("[", "\\["), ("\"", "\\\""), ("\n", "\\n"), ("\r", "\\r")):
        value = value.replace(old, new)
    return '"' + value + '"'


def write_if_changed(path, content):
    path.parent.mkdir(parents=True, exist_ok=True)
    if not path.exists() or path.read_text() != content:
        path.write_text(content)


def generate(values, out):
    write_if_changed(out / "board.tcl",
        f'set board_clock_period {1e9 / int(values["inputClockHz"], 0):.6f}\n' +
        f'set board_soc_clock_period {1e9 / int(values["clockHz"], 0):.9f}\n' +
        f'set configuration_slot_bytes {int(values.get("configurationSlotBytes", "0"), 0)}\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("board", help="directory under fpga/ containing board.h")
    parser.add_argument("--get", metavar="KEY", help="print a validated setting")
    args = parser.parse_args()
    values = load(args.board)
    if args.get:
        print(values[args.get])
    else:
        generate(values, build_root() / args.board)


if __name__ == "__main__":
    main()
