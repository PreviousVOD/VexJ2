ROOT := $(abspath ../..)
include $(ROOT)/sw/endian.mk
OUT ?= $(ROOT)/build$(ENDIAN_DIR)/ase
CROSS ?= $(ROOT)/tools/local/sh-none-elf/bin/sh-none-elf-
.PHONY: all
all: $(OUT)/monitor.bin $(OUT)/monitor.lst $(OUT)/monitor.shbin
$(OUT)/monitor.elf: entry.S monitor.c ase.x $(OUT)/.j2-endian $(ROOT)/sw/include/j2_mmio.h $(ROOT)/sw/include/j2_ubc_regs.h Makefile $(shell command -v $(CROSS)gcc)
	mkdir -p $(OUT)
	$(CROSS)gcc -m2 $(ENDIAN) -I$(ROOT)/sw/include -Os -Wall -Wextra -fno-leading-underscore -ffreestanding -fno-builtin -nostdlib -Wl,-Map,$(OUT)/monitor.map -T ase.x entry.S monitor.c -o $@
$(OUT)/monitor.bin: $(OUT)/monitor.elf
	@$(check_elf_endian)
	$(CROSS)objcopy -O binary $< $@
$(OUT)/monitor.lst: $(OUT)/monitor.elf
	$(CROSS)objdump -d $< > $@
$(OUT)/monitor.shbin: $(OUT)/monitor.bin
	python3 -c 'import pathlib, struct, sys; image = pathlib.Path(sys.argv[1]).read_bytes(); pathlib.Path(sys.argv[2]).write_bytes(struct.pack(">II", 0, len(image)) + image)' $< $@
