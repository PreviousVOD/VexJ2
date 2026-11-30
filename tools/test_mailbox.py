"""Check software bank addressing and field encodings; RTL tests cover FIFO effects."""
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SH_CC = ROOT / "tools/local/sh-none-elf/bin/sh-none-elf-gcc"


class MailboxHeaderTests(unittest.TestCase):
    def test_register_access_helpers(self):
        with tempfile.TemporaryDirectory() as directory:
            executable = Path(directory) / "mailbox"
            subprocess.run([
                "cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror",
                "-I", str(ROOT / "sw/include"), str(ROOT / "sw/tests/mailbox.c"),
                "-o", str(executable),
            ], check=True)
            subprocess.run([str(executable)], check=True)

    @unittest.skipUnless(SH_CC.exists(), "SH-2 toolchain not installed")
    def test_sh2_word_accesses(self):
        # Freestanding toolchain has no hosted assert.h; compile only the MMIO
        # wrappers here. A narrow RDATA load would consume a whole FIFO word.
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "access.c"
            assembly = Path(directory) / "access.s"
            source.write_text('''#include <stdint.h>

/* App */
#include "j2_mailbox.h"

uint32_t receive(uintptr_t base, unsigned core) {
    return mailbox_receive(base, core);
}

void send(uintptr_t base, unsigned core, uint32_t word) {
    mailbox_send(base, core, word);
}
''')
            for flag in ("-mb", "-ml"):
                subprocess.run([
                    str(SH_CC), "-m2", flag, "-ffreestanding", "-std=c11", "-O2",
                    "-Wall", "-Wextra", "-Werror", "-I", str(ROOT / "sw/include"),
                    "-S", str(source), "-o", str(assembly),
                ], check=True)
                instructions = assembly.read_text()
                self.assertRegex(instructions, r"mov\.l\s+@")
                self.assertRegex(instructions, r"mov\.l\s+r\d+,@")
                self.assertNotRegex(instructions, r"mov\.[bw]\s")


if __name__ == "__main__":
    unittest.main()
