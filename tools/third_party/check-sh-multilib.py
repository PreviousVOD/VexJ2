"""Link the SuperH CPU/endianness combinations and inspect the SH-2 ELFs with GDB."""

import argparse
import os
import re
import subprocess
import tempfile
from pathlib import Path


def check(install):
    prefix = install / "bin/sh-none-elf-"
    gcc = f"{prefix}gcc"
    gxx = f"{prefix}g++"
    gdb = f"{prefix}gdb"
    target_options = subprocess.check_output([gcc, "-Q", "--help=target"], text=True)
    cpus = re.findall(r"^\s*(-m[1-4][a-z0-9-]*)\s", target_options, re.MULTILINE)
    if not {"-m1", "-m2", "-m2a", "-m3", "-m4", "-m4a", "-m4al"}.issubset(cpus):
        raise SystemExit("missing expected SuperH CPU options")

    # GCC's SuperH multilib rules specify big-endian only for SH-1 and SH-2A.
    combinations = []
    for cpu in cpus:
        combinations.append((cpu, "big"))
        if cpu != "-m1" and not cpu.startswith("-m2a"):
            combinations.append((cpu, "little"))
    archives = {}
    with tempfile.TemporaryDirectory() as directory:
        work = Path(directory)
        source = work / "probe.cc"
        source.write_text(
            "#include <cstring>\n#include <new>\n"
            "const std::nothrow_t *volatile tag = &std::nothrow;\n"
            'extern "C" unsigned probe(const char *s, unsigned divisor) {\n'
            "    return std::strlen(s) / divisor;\n}\n"
        )
        elf = work / "probe.elf"
        link_map = work / "probe.map"
        for cpu, endian in [("", "little"), *combinations]:
            flags = [cpu, "-mb" if endian == "big" else "-ml"] if cpu else []
            subprocess.run([
                gxx, *flags, "-g", "-Os", "-fno-builtin", "-nostartfiles", "-Wl,-e,_probe",
                f"-Wl,-Map,{link_map}", source, "-o", elf,
            ], check=True)
            header = elf.read_bytes()[:52]
            encoding = 2 if endian == "big" else 1
            if (header[:6] != b"\x7fELF\x01" + bytes([encoding])
                    or int.from_bytes(header[18:20], endian) != 42):
                raise SystemExit(f"{flags}: expected a {endian}-endian ELF for EM_SH")

            if cpu != "-m2":
                continue
            # EF_SH_MACH_MASK selects the low five bits. EF_SH2 is 2.
            if int.from_bytes(header[36:40], endian) & 31 != 2:
                raise SystemExit(f"{flags}: unexpected SH-2 ELF flags")
            libgcc = subprocess.check_output([gcc, *flags, "-print-libgcc-file-name"], text=True)
            archive = Path(libgcc.strip()).resolve(strict=True)
            providers = {
                Path(line.split("(", 1)[0]).resolve()
                for line in link_map.read_text().splitlines()
                if line.endswith("libgcc.a(_udivsi3.o)")
            }
            if archive not in providers:
                raise SystemExit(f"{flags}: missing division helper from {archive}")
            output = subprocess.check_output([
                gdb, "-nx", "-batch", elf, "-ex", "show endian", "-ex", "disassemble probe",
            ], env={**os.environ, "LC_ALL": "C"}, text=True)
            if f"currently {endian} endian" not in output or "rts" not in output:
                raise SystemExit(f"{flags}: GDB could not disassemble the SH-2 probe\n{output}")
            archives[endian] = archive

    if archives["big"].samefile(archives["little"]):
        raise SystemExit("expected distinct SH-2 big- and little-endian libgcc archives")
    print(f"Verified the default and {len(combinations)} SuperH CPU/endian combinations")
    for endian, archive in archives.items():
        print(f"SH-2 {endian} endian: GDB disassembly and division helper from {archive}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("install", type=Path)
    check(parser.parse_args().install.resolve())
